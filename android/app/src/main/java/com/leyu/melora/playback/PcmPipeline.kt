package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.ToInt16PcmAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.ChannelMappingAudioProcessor
import androidx.media3.exoplayer.audio.ToFloatPcmAudioProcessor
import androidx.media3.exoplayer.audio.TrimmingAudioProcessor
import com.google.common.collect.ImmutableList
import com.google.common.primitives.ImmutableIntArray
import com.leyu.melora.playback.local.NativeDsdToPcm
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

internal interface AudioPipeline : Closeable {
    fun write(input: ByteBuffer, output: (ByteBuffer) -> Boolean): Boolean
    fun drain(trackEnd: Boolean, output: (ByteBuffer) -> Boolean): Boolean
    fun reset()
    override fun close() = reset()
}

/** 一段连续的 PCM。裁剪和声道映射保持原始字宽，音效和 Sonic 之间只传浮点样本。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PcmPipeline(
    inputFormat: Format,
    outputChannelMapping: ImmutableIntArray?,
    encoding: Int,
    start: Boolean,
    effectsEnabled: Boolean,
    speed: PlaybackParameters,
    chain: PlaybackAudioProcessorChain,
    outputRate: Int = inputFormat.sampleRate,
) : AudioPipeline {
    private val input = AudioProcessor.AudioFormat(inputFormat)
    private val trim = inputFormat.let { format ->
        val delay = if (start) format.encoderDelay else 0
        if (delay == 0 && format.encoderPadding == 0) null
        else TrimmingAudioProcessor().apply { setTrimFrameCount(delay, format.encoderPadding) }
    }
    private val pipeline: AudioProcessingPipeline?
    private var ending = false

    init {
        val stages = ImmutableList.builder<AudioProcessor>()
        trim?.let { stages.add(it) }
        outputChannelMapping?.let { map -> stages.add(ChannelMappingAudioProcessor().apply { setChannelMap(map) }) }
        chain.applyPlaybackParameters(speed)
        // 原速同格式时音效节点直接读写原字宽，切换预设不改变硬件输出。
        val resample = input.sampleRate != outputRate
        val floating = resample || speed != PlaybackParameters.DEFAULT ||
            input.encoding == C.ENCODING_PCM_FLOAT || encoding == C.ENCODING_PCM_FLOAT ||
            (effectsEnabled && input.encoding != encoding)
        if (floating && input.encoding != C.ENCODING_PCM_FLOAT) stages.add(ToFloatPcmAudioProcessor())
        if (resample) {
            val isPowerDecimation = input.sampleRate > outputRate &&
                input.sampleRate % outputRate == 0 &&
                (input.sampleRate / outputRate) in setOf(2, 4, 8)
            if (isPowerDecimation) stages.add(PcmDecimator(input.sampleRate / outputRate))
            else stages.add(PcmResampler(outputRate))
        }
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

    override fun write(input: ByteBuffer, output: (ByteBuffer) -> Boolean): Boolean {
        val pipe = pipeline ?: return output(input)
        if (!pump(pipe, output)) return false
        pipe.queueInput(input)
        return pump(pipe, output) && !input.hasRemaining()
    }

    override fun drain(trackEnd: Boolean, output: (ByteBuffer) -> Boolean): Boolean {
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

    override fun reset() { pipeline?.reset() }
}

/** 流式 DSD → S32 PCM（复用 FFmpeg libswresample），随后无缝接入现有 PcmPipeline。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class DsdToPcmPipeline(
    dsdByteRate: Int,
    private val channels: Int,
    pcmRate: Int,
    private val pcm: PcmPipeline,
) : AudioPipeline {
    private val converter = NativeDsdToPcm(dsdByteRate, channels, pcmRate)
    private val dsdIn = ByteBuffer.allocateDirect(DSD_CHUNK_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private val pcmOut = ByteBuffer.allocateDirect(PCM_BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private var pcmPending = false
    private var dsdDrained = false

    override fun write(input: ByteBuffer, output: (ByteBuffer) -> Boolean): Boolean {
        if (!flushPending(output)) return false
        while (input.hasRemaining()) {
            val remaining = input.remaining()
            val aligned = (remaining / channels) * channels
            if (aligned == 0) {
                input.position(input.limit())
                return true
            }
            val wrote = if (input.isDirect) {
                val chunk = minOf(aligned, DSD_CHUNK_BYTES)
                pcmOut.clear()
                converter.convert(input, chunk, pcmOut)
            } else {
                val chunk = minOf(aligned, DSD_CHUNK_BYTES)
                val oldLimit = input.limit()
                dsdIn.clear()
                input.limit(input.position() + chunk)
                dsdIn.put(input)
                input.limit(oldLimit)
                dsdIn.flip()
                pcmOut.clear()
                converter.convert(dsdIn, chunk, pcmOut)
            }
            if (wrote < 0) throw IllegalStateException("DSD to PCM conversion failed")
            if (wrote > 0) {
                pcmOut.flip()
                pcmPending = true
                if (!flushPending(output)) return false
            }
        }
        return true
    }

    override fun drain(trackEnd: Boolean, output: (ByteBuffer) -> Boolean): Boolean {
        if (!flushPending(output)) return false
        if (trackEnd && !dsdDrained && converter.isOpen) {
            while (true) {
                pcmOut.clear()
                val wrote = converter.convert(null, 0, pcmOut)
                if (wrote < 0) throw IllegalStateException("DSD to PCM drain failed")
                if (wrote == 0) {
                    dsdDrained = true
                    break
                }
                pcmOut.flip()
                pcmPending = true
                if (!flushPending(output)) return false
            }
        }
        return pcm.drain(trackEnd, output)
    }

    private fun flushPending(output: (ByteBuffer) -> Boolean): Boolean {
        if (!pcmPending) return true
        if (!pcm.write(pcmOut, output)) return false
        pcmOut.clear()
        pcmPending = false
        return true
    }

    override fun reset() {
        pcmPending = false
        dsdDrained = false
        pcmOut.clear()
        dsdIn.clear()
        converter.close()
        pcm.reset()
    }

    private companion object {
        const val DSD_CHUNK_BYTES = 16_384
        const val PCM_BUFFER_BYTES = 65_536
    }
}

/** 仅在超高采样率被拒绝时按 2、4 或 8 倍抽取。对称 Blackman 窗低通，跨包保留左右样本。 */
@androidx.annotation.OptIn(UnstableApi::class)
private class PcmDecimator(private val factor: Int) : BaseAudioProcessor() {
    private val radius = 48 * factor
    private val weights = DoubleArray(radius) { i ->
        val angle = PI * i / radius
        val cutoff = 0.94 / factor
        val sinc = if (i == 0) cutoff else sin(PI * i * cutoff) / (PI * i)
        sinc * (0.42 + 0.5 * cos(angle) + 0.08 * cos(2 * angle))
    }.apply {
        val gain = 2 * sum() - first()
        for (i in indices) this[i] /= gain
    }
    private var samples = FloatArray(0)
    private var retained = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat) =
        AudioProcessor.AudioFormat(inputAudioFormat.sampleRate / factor, inputAudioFormat.channelCount, C.ENCODING_PCM_FLOAT)

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        retained = radius
        samples = FloatArray(2 * radius * inputAudioFormat.channelCount)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (inputBuffer.hasRemaining()) convert(inputBuffer)
    }

    override fun onQueueEndOfStream() {
        // 下游短写期间上游会重复发送结束信号，不能再次填零或覆盖待取尾包。
        if (retained > 0) convert(null)
        retained = 0
    }

    private fun convert(input: ByteBuffer?) {
        val channels = inputAudioFormat.channelCount
        val start = retained * channels
        val frames = input?.remaining()?.div(inputAudioFormat.bytesPerFrame) ?: radius
        val size = (retained + frames) * channels
        if (size > samples.size) samples = samples.copyOf(size + radius * channels)
        if (input == null) samples.fill(0f, start, size)
        else {
            input.asFloatBuffer().get(samples, start, frames * channels)
            input.position(input.limit())
        }
        retained += frames
        // 途中只输出右侧样本已齐的帧。曲尾补零，按整段时长四舍五入一次。
        val rounding = if (input == null) factor / 2 else factor - 1
        val count = (retained - 2 * radius + rounding) / factor
        if (count <= 0) return
        val output = replaceOutputBuffer(count * outputAudioFormat.bytesPerFrame)
        repeat(count) { frame ->
            for (channel in 0 until channels) {
                val center = (radius + frame * factor) * channels + channel
                var sum = weights[0] * samples[center]
                for (i in 1 until radius) {
                    val offset = i * channels
                    sum += weights[i] * (samples[center - offset] + samples[center + offset])
                }
                output.putFloat(sum.toFloat().coerceIn(-1f, 1f))
            }
        }
        output.flip()
        samples.copyInto(samples, 0, count * factor * channels, size)
        retained -= count * factor
    }
}

/** 任意采样率转换（Blackman 窗 sinc），用于 USB 独占 DAC 不支持源采样率时（如 22.05/24/32/44.1→48 kHz）。 */
@androidx.annotation.OptIn(UnstableApi::class)
private class PcmResampler(private val outputRate: Int) : BaseAudioProcessor() {
    private var inputRate = 0
    private var channels = 0
    private var step = 1.0
    private var cutoff = 0.94
    private var radius = 16
    private var samples = FloatArray(0)
    private var weightBuf = DoubleArray(0)
    private var retained = 0
    private var phase = 0.0
    private var totalInputFrames = 0L
    private var totalOutputFrames = 0L
    private var eosPadded = false

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat) =
        AudioProcessor.AudioFormat(outputRate, inputAudioFormat.channelCount, C.ENCODING_PCM_FLOAT)

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        inputRate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount
        step = inputRate.toDouble() / outputRate.toDouble()
        cutoff = minOf(1.0, outputRate.toDouble() / inputRate.toDouble()) * 0.94
        radius = maxOf(8, ceil(8.0 * inputRate / outputRate).toInt()).coerceAtMost(64)
        samples = FloatArray(2 * radius * channels)
        weightBuf = DoubleArray(2 * radius + 2)
        retained = radius
        phase = radius.toDouble()
        totalInputFrames = 0L
        totalOutputFrames = 0L
        eosPadded = false
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val frames = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        val start = retained * channels
        val size = (retained + frames) * channels
        if (size > samples.size) samples = samples.copyOf(size + radius * channels)
        inputBuffer.asFloatBuffer().get(samples, start, frames * channels)
        inputBuffer.position(inputBuffer.limit())
        retained += frames
        totalInputFrames += frames
        emit(Long.MAX_VALUE)
    }

    override fun onQueueEndOfStream() {
        if (eosPadded) return
        eosPadded = true
        val padFrames = maxOf(radius, ceil(step).toInt() + 2)
        val start = retained * channels
        val size = (retained + padFrames) * channels
        if (size > samples.size) samples = samples.copyOf(size)
        samples.fill(0f, start, size)
        retained += padFrames
        val targetTotal = ((totalInputFrames.toDouble() * outputRate) / inputRate + 0.5).toLong()
        val remaining = (targetTotal - totalOutputFrames).coerceAtLeast(0L)
        emit(remaining)
    }

    private fun emit(maxFrames: Long) {
        if (maxFrames <= 0L) return
        var count = 0
        var probe = phase
        while (count.toLong() < maxFrames && probe + radius < retained) {
            count++
            probe += step
        }
        if (count <= 0) return
        val output = replaceOutputBuffer(count * outputAudioFormat.bytesPerFrame)
        val r = radius
        val invR = 1.0 / r
        val c = cutoff
        val ch = channels
        val sBuf = samples
        val wBuf = weightBuf
        for (f in 0 until count) {
            val center = phase
            val centerInt = floor(center).toInt()
            val startK = maxOf(0, centerInt - r)
            val endK = minOf(retained - 1, centerInt + r)
            val taps = endK - startK + 1
            var wSum = 0.0
            for (t in 0 until taps) {
                val d = (startK + t) - center
                val x = d * invR
                val w = if (abs(x) >= 1.0) 0.0 else {
                    val sinc = if (abs(d) < 1e-9) c else sin(PI * d * c) / (PI * d)
                    val angle = PI * x
                    sinc * (0.42 + 0.5 * cos(angle) + 0.08 * cos(2.0 * angle))
                }
                wBuf[t] = w
                wSum += w
            }
            val invWSum = if (wSum != 0.0) 1.0 / wSum else 1.0
            for (channel in 0 until ch) {
                var sum = 0.0
                var idx = startK * ch + channel
                for (t in 0 until taps) {
                    sum += wBuf[t] * sBuf[idx]
                    idx += ch
                }
                output.putFloat((sum * invWSum).toFloat().coerceIn(-1f, 1f))
            }
            phase += step
            totalOutputFrames++
        }
        output.flip()
        val consume = (floor(phase).toInt() - r).coerceIn(0, retained)
        if (consume > 0) {
            samples.copyInto(samples, 0, consume * ch, retained * ch)
            retained -= consume
            phase -= consume.toDouble()
        }
    }
}
