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
    process: Boolean,
    speed: PlaybackParameters,
    private val chain: PlaybackAudioProcessorChain,
) {
    private val input = AudioProcessor.AudioFormat(config.format)
    private val trim = config.format.let { format ->
        val delay = if (start) format.encoderDelay else 0
        if (delay == 0 && format.encoderPadding == 0) null
        else TrimmingAudioProcessor().apply { setTrimFrameCount(delay, format.encoderPadding) }
    }
    private val pipeline: AudioProcessingPipeline?
    private var ending = false
    private val fadeFormat: AudioProcessor.AudioFormat?
    private var fading: ByteBuffer? = null

    init {
        val stages = ImmutableList.builder<AudioProcessor>()
        trim?.let { stages.add(it) }
        config.outputChannelMapping?.let { map -> stages.add(ChannelMappingAudioProcessor().apply { setChannelMap(map) }) }
        chain.applyPlaybackParameters(speed)
        if (process || encoding == C.ENCODING_PCM_FLOAT) {
            if (input.encoding != C.ENCODING_PCM_FLOAT) stages.add(ToFloatPcmAudioProcessor())
            if (rate != input.sampleRate) stages.add(PcmSampleRateProcessor(rate))
            if (process) stages.add(*chain.audioProcessors)
        }
        if (encoding == C.ENCODING_PCM_16BIT && (process || input.encoding != encoding)) {
            stages.add(ToInt16PcmAudioProcessor())
        } else if (encoding == C.ENCODING_PCM_24BIT && input.encoding == C.ENCODING_PCM_FLOAT) {
            stages.add(FlacPcm24Processor())
        }
        val processors = stages.build()
        pipeline = if (processors.isEmpty()) null else AudioProcessingPipeline(processors).apply {
            configure(input)
            flush(AudioProcessor.StreamMetadata.DEFAULT)
        }.takeIf { it.isOperational }
        fadeFormat = if (!process && chain.fadingIn) pipeline?.outputAudioFormat ?: input else null
    }

    // 原速旁路没有 Sonic。按实际输出格式淡入，避免漏掉大端、8 位等需要先转换的输入。
    private fun emit(bytes: ByteBuffer, output: (ByteBuffer) -> Boolean): Boolean {
        val format = fadeFormat ?: return output(bytes)
        if (fading == null && !chain.fadingIn) return output(bytes)
        val copy = fading ?: ByteBuffer.allocateDirect(bytes.remaining()).order(java.nio.ByteOrder.nativeOrder()).apply {
            put(bytes.duplicate())
            flip()
            chain.fadeHead(this, format)
            fading = this
        }
        if (!output(copy)) return false
        fading = null
        bytes.position(bytes.limit())
        return true
    }

    fun write(input: ByteBuffer, output: (ByteBuffer) -> Boolean): Boolean {
        val pipe = pipeline ?: return emit(input, output)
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
            if (!emit(bytes, output)) return false
        }
    }

    fun reset() { pipeline?.reset() }
}
