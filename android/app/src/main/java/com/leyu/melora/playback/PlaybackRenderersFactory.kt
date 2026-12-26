package com.leyu.melora.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import android.media.AudioFormat
import android.media.MediaFormat
import androidx.media3.extractor.FlacStreamMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.Renderer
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
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import com.leyu.melora.playback.usb.DsdModeDecision
import com.leyu.melora.playback.usb.UsbDirectAudioOutput
import com.leyu.melora.playback.usb.UsbDirectAudioOutputProvider
import com.leyu.melora.playback.usb.UsbExclusiveAudio
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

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
        // 扩展格式由本地数据源输出 PCM，渲染层保持平台默认解码与音效链。
        val renderer = object : MediaCodecAudioRenderer(
            context, audioCodecFactory, mediaCodecSelector, enableDecoderFallback,
            eventHandler, eventListener, audioSink,
        ) {
            override fun onDisabled() {
                // 停用和跳转都会触发 flush，停用时需要一并释放设备路由。
                (audioSink as PcmOutputSink).releaseStream()
                super.onDisabled()
            }

            override fun onStreamChanged(formats: Array<Format>, startPositionUs: Long, offsetUs: Long,
                mediaPeriodId: MediaSource.MediaPeriodId) {
                outputProbe.reset(mediaPeriodId.periodUid)
                super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
            }

            override fun getMediaFormat(format: Format, codecMimeType: String, codecMaxInputSize: Int,
                codecOperatingRate: Float): MediaFormat {
                val result = super.getMediaFormat(format, codecMimeType, codecMaxInputSize, codecOperatingRate)
                // FLAC 解码器默认可能输出 16 位。仅高位深 STREAMINFO 请求浮点，最终以实际解码结果为准。
                if (format.flacBits() > 16) {
                    result.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
                }
                return result
            }

            override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
                // 以本次解码输出对应的流为准，不能沿用上首或预读项的位深。
                (audioSink as PcmOutputSink).flacBits = format.flacBits()
                super.onOutputFormatChanged(format, mediaFormat)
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
                val failure = message as? AudioOutputProbe.Failure ?: return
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
        val tracks = AudioTrackAudioOutputProvider.Builder(context).apply {
            if (route.hasHisenseHifi) {
                setAudioTrackBufferSizeProvider { min, encoding, mode, frameSize, rate, bitrate, speed ->
                    if (route.prefersWiredHifi(rate)) min
                    else DefaultAudioSink.AudioTrackBufferSizeProvider.DEFAULT
                        .getBufferSizeInBytes(min, encoding, mode, frameSize, rate, bitrate, speed)
                }
            }
        }.build()
        val usbOutputs = UsbDirectAudioOutputProvider(
            sessionProvider = { UsbExclusiveAudio.state.value.activeSession },
            onDisconnected = UsbExclusiveAudio::onStreamDisconnected,
        )
        fun wrapUsbOutput(usbOutput: UsbDirectAudioOutput): AudioOutput {
            val handle = UsbAudioHandle(usbOutput)
            outputRoute.attach(handle)
            outputProbe.reset()
            route.attachUsbExclusive(usbOutput)
            return object : ForwardingAudioOutput(usbOutput) {
                override fun play() {
                    super.play()
                    if (outputRoute.track === handle) route.refreshUsbExclusive(usbOutput)
                }

                override fun pause() {
                    super.pause()
                    if (outputRoute.track === handle) route.refreshUsbExclusive(usbOutput)
                }

                override fun stop() {
                    super.stop()
                    if (outputRoute.track === handle) route.refreshUsbExclusive(usbOutput)
                }

                override fun setVolume(volume: Float) {
                    super.setVolume(volume)
                    if (outputRoute.track === handle) route.refreshUsbExclusive(usbOutput)
                }

                override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
                    val before = buffer.position()
                    val handled = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
                    outputProbe.wrote(buffer.position() - before)
                    return handled
                }

                override fun release() {
                    route.detachUsbExclusive(usbOutput)
                    outputRoute.detach(handle)
                    super.release()
                }
            }
        }
        val usbConnector = object : UsbExclusiveConnector {
            override fun openPcm(formatConfig: AudioOutputProvider.FormatConfig): Pair<AudioOutputProvider.OutputConfig, AudioOutput>? {
                if (UsbExclusiveAudio.state.value.activeSession == null) return null
                val config = try {
                    usbOutputs.getOutputConfig(formatConfig)
                } catch (_: AudioOutputProvider.ConfigurationException) {
                    return null
                }
                val usbOutput = try {
                    usbOutputs.getAudioOutput(config) as UsbDirectAudioOutput
                } catch (_: AudioOutputProvider.InitializationException) {
                    return null
                }
                return config to wrapUsbOutput(usbOutput)
            }

            override fun openDsd(decision: DsdModeDecision, sessionId: Int): Pair<AudioOutputProvider.OutputConfig, AudioOutput>? {
                val (config, usbOutput) = usbOutputs.openDsdOutput(decision, sessionId) ?: return null
                return config to wrapUsbOutput(usbOutput)
            }
        }
        val outputs = object : ForwardingAudioOutputProvider(tracks) {
            override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig =
                tracks.getOutputConfig(formatConfig)

            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                val selection = route.prepare(config)
                val output = try {
                    tracks.getAudioOutput(config)
                } catch (error: AudioOutputProvider.InitializationException) {
                    if (selection == null) throw error
                    route.clearPreference()
                    tracks.getAudioOutput(config)
                }
                val track = output.audioTrack
                val handle = AudioTrackHandle(track)
                outputRoute.attach(handle)
                outputProbe.reset()
                fun refresh() {
                    if (outputRoute.track !== handle) return
                    outputRoute.refresh(handle)
                    route.refresh(track)
                }
                route.attach(track)
                val playbackHandler = Handler(checkNotNull(Looper.myLooper()))
                val routeListener = AudioRouting.OnRoutingChangedListener { refresh() }
                track.addOnRoutingChangedListener(routeListener, playbackHandler)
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
                        if (outputRoute.track === handle) AudioOutputSignal.registerRefresh(null)
                        route.detach(track)
                        outputRoute.detach(handle)
                        track.removeOnRoutingChangedListener(routeListener)
                        super.release()
                    }
                }
            }
        }
        return PcmOutputSink(outputs, effects, outputProbe, route, tracks::getAudioCapabilities, usbConnector)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun Format.flacBits(): Int {
    if (sampleMimeType != MimeTypes.AUDIO_FLAC) return 0
    val header = initializationData.firstOrNull() ?: return 0
    // Media3 FLAC 初始化数据包含 4 字节 fLaC、4 字节块头和 34 字节 STREAMINFO。
    if (header.size < 42 || header[0] != 0x66.toByte() || header[1] != 0x4c.toByte() ||
        header[2] != 0x61.toByte() || header[3] != 0x43.toByte()) return 0
    return FlacStreamMetadata(header, 8).bitsPerSample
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

internal interface ActiveAudioHandle {
    val outputTypes: List<Int>
    val sampleRate: Int
    val headPositionFrames: Int
}

private class AudioTrackHandle(private val track: AudioTrack) : ActiveAudioHandle {
    override val outputTypes: List<Int> get() = track.routedOutputTypes()
    override val sampleRate: Int get() = track.sampleRate
    override val headPositionFrames: Int get() = track.playbackHeadPosition
}

@androidx.annotation.OptIn(UnstableApi::class)
private class UsbAudioHandle(private val output: UsbDirectAudioOutput) : ActiveAudioHandle {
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
