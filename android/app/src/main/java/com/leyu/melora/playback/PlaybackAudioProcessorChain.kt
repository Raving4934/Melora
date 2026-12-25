package com.leyu.melora.playback

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos

/** 仅处理切速时 Sonic 补零排空的尾包及下一段的开头，保持原有帧数和媒体时钟。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackAudioProcessorChain(private val effects: PcmEffectsAudioProcessor) : AudioProcessorChain {
    // AudioSink / AudioProcessor 的请求、排空、flush 与取样都由 Media3 播放线程串行调用。
    private enum class SpeedDrain { Idle, Requested, SonicTail }

    private val sonic = FastSonicAudioProcessor()
    private val stages = listOf<AudioProcessor>(effects, sonic)
    private var applied = PlaybackParameters.DEFAULT
    private var speedDrain = SpeedDrain.Idle
    private var nextFadeFrames = 0
    private var headFrames = 0
    private var headOffset = 0
    private val outputs = stages.map { stage ->
        object : AudioProcessor by stage {
            private var nextFormat = AudioProcessor.AudioFormat.NOT_SET
            private var format = AudioProcessor.AudioFormat.NOT_SET

            override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
                stage.configure(inputAudioFormat).also { nextFormat = it }

            @Deprecated("Use flush(streamMetadata)")
            override fun flush() = flush(AudioProcessor.StreamMetadata.DEFAULT)

            override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
                if (stage === sonic && speedDrain == SpeedDrain.SonicTail) speedDrain = SpeedDrain.Idle
                format = nextFormat
                stage.flush(streamMetadata)
            }

            override fun reset() {
                onDiscontinuity()
                nextFormat = AudioProcessor.AudioFormat.NOT_SET
                format = AudioProcessor.AudioFormat.NOT_SET
                stage.reset()
            }

            override fun queueEndOfStream() {
                if (stage === sonic && speedDrain == SpeedDrain.Requested) speedDrain = SpeedDrain.SonicTail
                stage.queueEndOfStream()
            }

            override fun getOutput(): ByteBuffer {
                val buffer = stage.output
                val smoothingTail = stage === sonic && speedDrain == SpeedDrain.SonicTail
                if ((!smoothingTail && headOffset >= headFrames) || !buffer.hasRemaining()) return buffer
                val frames = buffer.remaining() / format.bytesPerFrame
                if (frames == 0) return buffer
                if (headOffset < headFrames && (applied == PlaybackParameters.DEFAULT || stage === stages.lastOrNull { it.isActive })) {
                    fadeHead(buffer, format)
                }
                if (smoothingTail) {
                    nextFadeFrames = smoothSonicTail(buffer, format)
                }
                return buffer
            }
        }
    }.toTypedArray<AudioProcessor>()

    override fun getAudioProcessors(): Array<AudioProcessor> = outputs

    fun onSpeedChangeRequested(parameters: PlaybackParameters) {
        // 下发后 AudioSink 会排空旧段，哪怕用户在取走尾包前又切回原倍速。
        if (parameters != applied && speedDrain == SpeedDrain.Idle) speedDrain = SpeedDrain.Requested
    }

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        sonic.setSpeed(playbackParameters.speed)
        sonic.setPitch(playbackParameters.pitch)
        effects.retainHistoryOnNextFlush = speedDrain != SpeedDrain.Idle
        if (nextFadeFrames > 0) {
            headFrames = nextFadeFrames
            headOffset = 0
        }
        nextFadeFrames = 0
        speedDrain = SpeedDrain.Idle
        applied = playbackParameters
        return playbackParameters
    }

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean = false

    override fun getMediaDuration(playoutDuration: Long): Long =
        if (sonic.isActive) sonic.getMediaDuration(playoutDuration) else playoutDuration

    override fun getSkippedOutputFrameCount(): Long = 0L

    fun onDiscontinuity() {
        effects.retainHistoryOnNextFlush = false
        speedDrain = SpeedDrain.Idle
        nextFadeFrames = 0
        headOffset = 0
        headFrames = 0
    }

    private fun fadeHead(buffer: ByteBuffer, format: AudioProcessor.AudioFormat) {
        val count = minOf(buffer.remaining() / format.bytesPerFrame, headFrames - headOffset)
        for (frame in 0 until count) {
            buffer.scaleFrame(frame, format, fadeGain(headOffset + frame, headFrames))
        }
        headOffset += count
    }

    private fun smoothSonicTail(buffer: ByteBuffer, format: AudioProcessor.AudioFormat): Int {
        val channels = format.channelCount
        val frames = buffer.remaining() / format.bytesPerFrame
        // 排空会在尾包内部把波形骤然接到补零段。仅在此尾包用短时间常数压低台阶，保留更多高频。
        val blend = 1f / (1f + format.sampleRate * 0.00035f)
        for (channel in 0 until channels) {
            var offset = buffer.position() + channel * format.bytesPerFrame / channels
            var sample = buffer.pcmSample(offset, format.encoding).toFloat()
            repeat(frames) {
                sample += blend * (buffer.pcmSample(offset, format.encoding).toFloat() - sample)
                buffer.putPcmSample(offset, format.encoding, sample.toDouble())
                offset += format.bytesPerFrame
            }
        }
        val fadeFrames = (format.sampleRate / 250).coerceAtLeast(2)
        val count = minOf(fadeFrames, frames)
        for (frame in 0 until count) {
            buffer.scaleFrame(frames - count + frame, format, fadeGain(count - 1 - frame, count))
        }
        return fadeFrames
    }

    private fun fadeGain(frame: Int, length: Int): Float =
        ((1.0 - cos(PI * frame / (length - 1).coerceAtLeast(1))) * 0.5).toFloat()

    private fun ByteBuffer.scaleFrame(frame: Int, format: AudioProcessor.AudioFormat, gain: Float) {
        var offset = position() + frame * format.bytesPerFrame
        repeat(format.channelCount) {
            putPcmSample(offset, format.encoding, pcmSample(offset, format.encoding) * gain)
            offset += format.bytesPerFrame / format.channelCount
        }
    }
}
