package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/** 仅处理切速时 Sonic 补零排空的尾包及下一段的开头，保持原有帧数和媒体时钟。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackAudioProcessorChain(private val effects: PcmEffectsAudioProcessor) :
    DefaultAudioSink.DefaultAudioProcessorChain(effects) {
    // AudioSink / AudioProcessor 的请求、排空、flush 与取样都由 Media3 播放线程串行调用。
    private enum class SpeedDrain { Idle, Requested, SonicTail }

    // 静音跳过未启用，Media3 的该节点只接受 16 位，不能进入浮点管线。
    private val stages = super.getAudioProcessors().filterNot { it is SilenceSkippingAudioProcessor }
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
                if (stage is SonicAudioProcessor && speedDrain == SpeedDrain.SonicTail) speedDrain = SpeedDrain.Idle
                if (stage === effects && format != nextFormat) effects.retainHistoryOnNextFlush = false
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
                if (stage is SonicAudioProcessor && speedDrain == SpeedDrain.Requested) speedDrain = SpeedDrain.SonicTail
                stage.queueEndOfStream()
            }

            override fun getOutput(): ByteBuffer {
                val buffer = stage.output
                val smoothingTail = stage is SonicAudioProcessor && speedDrain == SpeedDrain.SonicTail
                if ((!smoothingTail && headOffset >= headFrames) || !buffer.hasRemaining()) return buffer
                val frames = buffer.remaining() / format.bytesPerFrame
                if (frames == 0) return buffer
                if (headOffset < headFrames && stage === stages.lastOrNull { it.isActive }) {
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
        val next = super.applyPlaybackParameters(playbackParameters)
        effects.retainHistoryOnNextFlush = speedDrain != SpeedDrain.Idle
        if (nextFadeFrames > 0) {
            headFrames = nextFadeFrames
            headOffset = 0
        }
        nextFadeFrames = 0
        speedDrain = SpeedDrain.Idle
        applied = next
        return next
    }

    fun onDiscontinuity() {
        effects.retainHistoryOnNextFlush = false
        speedDrain = SpeedDrain.Idle
        nextFadeFrames = 0
        headOffset = 0
        headFrames = 0
    }

    val fadingIn get() = headOffset < headFrames

    fun fadeHead(buffer: ByteBuffer, format: AudioProcessor.AudioFormat) {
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
        val floating = format.encoding == C.ENCODING_PCM_FLOAT
        for (channel in 0 until channels) {
            var offset = buffer.position() + channel * format.bytesPerFrame / channels
            var sample = buffer.sample(offset, floating)
            repeat(frames) {
                sample += blend * (buffer.sample(offset, floating) - sample)
                buffer.store(offset, floating, sample)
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

    private fun ByteBuffer.sample(offset: Int, floating: Boolean) =
        if (floating) getFloat(offset) else getShort(offset).toFloat()

    private fun ByteBuffer.store(offset: Int, floating: Boolean, value: Float) {
        if (floating) putFloat(offset, value) else putShort(offset, value.roundToInt().toShort())
    }

    private fun ByteBuffer.scaleFrame(frame: Int, format: AudioProcessor.AudioFormat, gain: Float) {
        var offset = position() + frame * format.bytesPerFrame
        repeat(format.channelCount) {
            when (format.encoding) {
                C.ENCODING_PCM_FLOAT -> putFloat(offset, getFloat(offset) * gain)
                C.ENCODING_PCM_16BIT -> putShort(offset, (getShort(offset) * gain).roundToInt().toShort())
                C.ENCODING_PCM_24BIT -> {
                    val sample = (getShort(offset).toInt() and 65535) or (get(offset + 2).toInt() shl 16)
                    val value = (sample * gain).roundToInt()
                    putShort(offset, value.toShort())
                    put(offset + 2, (value shr 16).toByte())
                }
                C.ENCODING_PCM_32BIT -> putInt(offset, (getInt(offset) * gain.toDouble()).roundToInt())
                else -> error("无效的 PCM 输出编码 ${format.encoding}")
            }
            offset += format.bytesPerFrame / format.channelCount
        }
    }
}
