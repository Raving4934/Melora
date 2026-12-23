package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ToInt16PcmAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ChannelMappingAudioProcessor
import androidx.media3.exoplayer.audio.ToFloatPcmAudioProcessor
import androidx.media3.exoplayer.audio.TrimmingAudioProcessor
import com.google.common.collect.ImmutableList
import java.nio.ByteBuffer

/** 一段连续的 PCM。裁剪和声道映射保持原始字宽，音效、SRC、Sonic 之间只传浮点样本。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PcmPipeline(
    config: AudioSink.AudioSinkConfig,
    encoding: Int,
    rate: Int,
    start: Boolean,
    effectsEnabled: Boolean,
    speed: PlaybackParameters,
    chain: PlaybackAudioProcessorChain,
) {
    private val input = AudioProcessor.AudioFormat(config.format)
    private val trim = config.format.let { format ->
        val delay = if (start) format.encoderDelay else 0
        if (delay == 0 && format.encoderPadding == 0) null
        else TrimmingAudioProcessor().apply { setTrimFrameCount(delay, format.encoderPadding) }
    }
    private val pipeline: AudioProcessingPipeline?
    private var ending = false

    init {
        val stages = ImmutableList.builder<AudioProcessor>()
        trim?.let { stages.add(it) }
        config.outputChannelMapping?.let { map -> stages.add(ChannelMappingAudioProcessor().apply { setChannelMap(map) }) }
        chain.applyPlaybackParameters(speed)
        // 原速同格式时音效节点直接读写原字宽，切换预设不改变硬件输出。
        val floating = speed != PlaybackParameters.DEFAULT || rate != input.sampleRate ||
            input.encoding == C.ENCODING_PCM_FLOAT || encoding == C.ENCODING_PCM_FLOAT ||
            (effectsEnabled && input.encoding != encoding)
        if (floating && input.encoding != C.ENCODING_PCM_FLOAT) stages.add(ToFloatPcmAudioProcessor())
        if (rate != input.sampleRate) stages.add(PcmSampleRateProcessor(rate))
        if (effectsEnabled) {
            // Sonic 只在变速时参与，不向它提交原生的 24/32 位整数。
            if (speed == PlaybackParameters.DEFAULT) stages.add(chain.audioProcessors.first())
            else stages.add(*chain.audioProcessors)
        }
        if (encoding == C.ENCODING_PCM_16BIT && (floating || input.encoding != encoding)) {
            stages.add(ToInt16PcmAudioProcessor())
        } else if (floating && encoding != C.ENCODING_PCM_FLOAT) {
            stages.add(FloatToWidePcmProcessor(encoding))
        }
        val processors = stages.build()
        pipeline = if (processors.isEmpty()) null else AudioProcessingPipeline(processors).apply {
            configure(input)
            flush(AudioProcessor.StreamMetadata.DEFAULT)
        }.takeIf { it.isOperational }
    }

    fun write(input: ByteBuffer, output: (ByteBuffer) -> Boolean): Boolean {
        val pipe = pipeline ?: return output(input)
        if (!pump(pipe, output)) return false
        pipe.queueInput(input)
        return pump(pipe, output) && !input.hasRemaining()
    }

    fun drain(trackEnd: Boolean, output: (ByteBuffer) -> Boolean): Boolean {
        val pipe = pipeline ?: return true
        if (!ending) {
            if (!pump(pipe, output)) return false
            // 仅切歌或真正结束时丢弃编码器补齐的尾帧。曲中切速要先完整送出这段音频。
            if (trackEnd) trim?.configure(input)
            pipe.queueEndOfStream()
            ending = true
        }
        return pump(pipe, output) && pipe.isEnded
    }

    private fun pump(pipe: AudioProcessingPipeline, output: (ByteBuffer) -> Boolean): Boolean {
        while (true) {
            val bytes = pipe.output
            if (!bytes.hasRemaining()) return true
            if (!output(bytes)) return false
        }
    }

    fun reset() { pipeline?.reset() }
}
