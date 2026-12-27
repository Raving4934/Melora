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
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

internal interface AudioPipeline : Closeable {
    fun write(input: ByteBuffer, output: (ByteBuffer) -> Boolean): Boolean
    fun drain(trackEnd: Boolean, output: (ByteBuffer) -> Boolean): Boolean
    /** 跳转和退出时丢弃缓存，并清空共享处理器的状态。 */
    fun reset()

    /** 旧段排空后只释放自有资源，共享处理器继续供下一段使用。 */
    override fun close() = Unit
}

internal fun canDecimatePcm(input: Int, output: Int): Boolean =
    output > 0 && input % output == 0 && when (input / output) {
        2, 4, 8 -> true
        else -> false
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
        if (resample) stages.add(PcmResampler(input.sampleRate, outputRate))
        if (effectsEnabled) {
            // Sonic 只在变速时参与，不向它提交原生的 24/32 位整数。
            if (speed == PlaybackParameters.DEFAULT) stages.add(chain.audioProcessors.first())
            else stages.add(*chain.audioProcessors)
        }
        if (floating && encoding != C.ENCODING_PCM_FLOAT) {
            stages.add(FloatToIntegerPcmProcessor(encoding))
        } else if (!floating && encoding == C.ENCODING_PCM_16BIT && input.encoding != encoding) {
            stages.add(ToInt16PcmAudioProcessor())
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

internal object NativeDsp {
    init { System.loadLibrary("melora_dsp") }

    external fun pack(input: ByteBuffer, offset: Int, size: Int, output: ByteBuffer, capacity: Int, width: Int): Int
    external fun create(rate: Int, channels: Int, speed: Float, pitch: Float, outputRate: Int, floats: Boolean): Long
    external fun queue(handle: Long, input: ByteBuffer?, offset: Int, size: Int): Long
    external fun read(handle: Long, output: ByteBuffer, size: Int): Int
    external fun flush(handle: Long)
    external fun release(handle: Long)
}

/** 只在浮点处理后的输出边界量化一次。原始整数直通不进入这里。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class FloatToIntegerPcmProcessor(private val encoding: Int) : BaseAudioProcessor() {
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat) = AudioProcessor.AudioFormat(
        inputAudioFormat.sampleRate, inputAudioFormat.channelCount, encoding,
    )

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val width = outputAudioFormat.bytesPerFrame / outputAudioFormat.channelCount
        val bytes = inputBuffer.remaining() / Float.SIZE_BYTES * width
        val output = replaceOutputBuffer(bytes)
        check(NativeDsp.pack(inputBuffer, inputBuffer.position(), inputBuffer.remaining(), output, bytes, width) == bytes)
        inputBuffer.position(inputBuffer.limit())
        output.limit(bytes)
    }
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
            val chunk = minOf(aligned, DSD_CHUNK_BYTES)
            val src = if (input.isDirect) input else {
                val oldLimit = input.limit()
                input.limit(input.position() + chunk)
                dsdIn.clear()
                dsdIn.put(input).flip()
                input.limit(oldLimit)
                dsdIn
            }
            pcmOut.clear()
            val wrote = converter.convert(src, chunk, pcmOut)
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
        // 关闭当前转换器前先送完滤波器尾帧，曲中切速也会替换这段转换器。
        while (!dsdDrained) {
            pcmOut.clear()
            val wrote = converter.convert(null, 0, pcmOut)
            check(wrote >= 0) { "DSD to PCM drain failed" }
            dsdDrained = wrote == 0
            if (!dsdDrained) {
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
        close()
        pcm.reset()
    }

    override fun close() = converter.close()

    private companion object {
        const val DSD_CHUNK_BYTES = 16_384
        const val PCM_BUFFER_BYTES = 65_536
    }
}

/** 同一条 Blackman 窗 sinc 流水线。2/4/8 倍抽取沿用对称长滤波器，其余按采样率比复用各相位的系数。 */
@androidx.annotation.OptIn(UnstableApi::class)
private class PcmResampler(inputRate: Int, private val outputRate: Int) : BaseAudioProcessor() {
    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    private val divisor = gcd(inputRate, outputRate)
    private val step = inputRate / divisor
    private val phases = outputRate / divisor
    private val symmetric = canDecimatePcm(inputRate, outputRate)
    private val radius = if (symmetric) 48 * step else ceil(8.0 * step / phases).toInt().coerceIn(8, 64)
    private val cutoff = 0.94 * minOf(1.0, phases.toDouble() / step)
    private val taps = if (symmetric) radius else 2 * radius
    // 44.1 → 48 kHz 只需 160 组。限制系数表在 512 KiB 内，互质大分母按需复用一组工作区。
    private val cached = phases <= 65_536 / taps
    private val kernels = Array(if (cached) phases else 1) { phase ->
        DoubleArray(taps).also { if (cached) fillKernel(it, phase) }
    }
    private var samples = FloatArray(0)
    private var retained = 0
    // 相对当前缓冲区的窗起点，单位为 1/phases 个输入帧。移走整帧不会改变小数相位。
    private var next = 0L

    private fun fillKernel(weights: DoubleArray, phase: Int) {
        val shift = phase.toDouble() / phases
        for (i in weights.indices) {
            val d = if (symmetric) i.toDouble() else i - radius + 1 - shift
            val angle = PI * d / radius
            val sinc = if (d == 0.0) cutoff else sin(PI * d * cutoff) / (PI * d)
            weights[i] = if (d == radius.toDouble()) 0.0 else sinc * (0.42 + 0.5 * cos(angle) + 0.08 * cos(2 * angle))
        }
        val gain = if (symmetric) 2 * weights.sum() - weights.first() else weights.sum()
        for (i in weights.indices) weights[i] /= gain
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat) =
        AudioProcessor.AudioFormat(outputRate, inputAudioFormat.channelCount, C.ENCODING_PCM_FLOAT)

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        next = 0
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
        // 右侧样本已齐且时长足够才输出。曲末补零只补齐滤波窗口，不计入音频时长。
        val window = (retained - 2L * radius) * phases - next
        val duration = if (input == null) window else window + radius * phases
        val count = minOf((window + step - 1) / step, (duration + step / 2) / step).toInt()
        if (count <= 0) return
        val output = replaceOutputBuffer(count * outputAudioFormat.bytesPerFrame)
        repeat(count) {
            val offset = (next / phases).toInt() * channels
            val phase = (next % phases).toInt()
            val weights = if (cached) kernels[phase] else kernels[0].also { fillKernel(it, phase) }
            for (channel in 0 until channels) {
                val first = offset + channel
                var sum = 0.0
                if (symmetric) {
                    val center = first + radius * channels
                    sum = weights[0] * samples[center]
                    for (i in 1 until radius) {
                        val delta = i * channels
                        sum += weights[i] * (samples[center - delta] + samples[center + delta])
                    }
                } else {
                    for (i in weights.indices) sum += weights[i] * samples[first + (i + 1) * channels]
                }
                output.putFloat(sum.toFloat().coerceIn(-1f, 1f))
            }
            next += step
        }
        output.flip()
        if (input == null) return
        val consumed = minOf(next / phases, retained.toLong()).toInt()
        samples.copyInto(samples, 0, consumed * channels, size)
        retained -= consumed
        next -= consumed.toLong() * phases
    }
}
