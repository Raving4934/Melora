package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.ToInt16PcmAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.ChannelMappingAudioProcessor
import androidx.media3.exoplayer.audio.ToFloatPcmAudioProcessor
import androidx.media3.exoplayer.audio.TrimmingAudioProcessor
import com.google.common.collect.ImmutableList
import com.google.common.primitives.ImmutableIntArray
import com.leyu.melora.playback.local.NativeDsdToPcm
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal interface AudioPipeline : Closeable {
    val sourceDurationUs: Long
    fun write(input: ByteBuffer, output: (ByteBuffer) -> Boolean): Boolean
    fun drain(trackEnd: Boolean, output: (ByteBuffer) -> Boolean): Boolean
    fun changeSpeed(speed: PlaybackParameters, output: (ByteBuffer) -> Boolean): Boolean
    /** 跳转和退出时丢弃缓存，并清空共享处理器的状态。 */
    fun reset()

    /** 旧段排空后只释放自有资源，共享处理器继续供下一段使用。 */
    override fun close()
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
    private val encoding: Int,
    start: Boolean,
    private val effectsEnabled: Boolean,
    speed: PlaybackParameters,
    private val chain: PlaybackAudioProcessorChain,
    outputRate: Int = inputFormat.sampleRate,
) : AudioPipeline {
    private val input = AudioProcessor.AudioFormat(inputFormat)
    private val trim = inputFormat.let { format ->
        val delay = if (start) format.encoderDelay else 0
        if (delay == 0 && format.encoderPadding == 0) null
        else TrimmingAudioProcessor().apply { setTrimFrameCount(delay, format.encoderPadding) }
    }
    private val source: AudioProcessingPipeline?
    private val prepared: AudioProcessor.AudioFormat
    private var processing: AudioProcessingPipeline?
    private var sourceEnding = false
    private var processingEnding = false
    private var preparedBytes = 0L
    override val sourceDurationUs: Long
        get() = Util.sampleCountToDurationUs(preparedBytes / prepared.bytesPerFrame, prepared.sampleRate)

    init {
        val stages = ImmutableList.builder<AudioProcessor>()
        trim?.let { stages.add(it) }
        outputChannelMapping?.let { map -> stages.add(ChannelMappingAudioProcessor().apply { setChannelMap(map) }) }
        if (input.sampleRate != outputRate) {
            val resampler = PcmResampler(input, outputRate)
            // 改采样率时在滤波器读入整数帧的同时规整到浮点，省去整块中转。
            if (input.encoding != C.ENCODING_PCM_FLOAT && !resampler.readsIntegers) stages.add(ToFloatPcmAudioProcessor())
            stages.add(resampler)
        }
        val processors = stages.build()
        val inputPipeline = if (processors.isEmpty()) null else AudioProcessingPipeline(processors)
        prepared = inputPipeline?.configure(input) ?: input
        inputPipeline?.flush(AudioProcessor.StreamMetadata.DEFAULT)
        source = inputPipeline?.takeIf { it.isOperational }
        processing = processingPipeline(speed)
    }

    private fun processingPipeline(speed: PlaybackParameters): AudioProcessingPipeline? {
        val stages = ImmutableList.builder<AudioProcessor>()
        // 位完美输出跳过处理节点，同时结束上一段留下的淡入和音效状态。
        if (!effectsEnabled) chain.onDiscontinuity()
        chain.applyPlaybackParameters(speed)
        // 原速同格式时音效节点直接读写原字宽，切换预设不改变硬件输出。
        val floating = speed != PlaybackParameters.DEFAULT || prepared.encoding == C.ENCODING_PCM_FLOAT ||
            encoding == C.ENCODING_PCM_FLOAT || (effectsEnabled && prepared.encoding != encoding)
        if (floating && prepared.encoding != C.ENCODING_PCM_FLOAT) stages.add(ToFloatPcmAudioProcessor())
        if (effectsEnabled) {
            // Sonic 只在变速时参与，不向它提交原生的 24/32 位整数。
            if (speed == PlaybackParameters.DEFAULT) stages.add(chain.audioProcessors.first())
            else stages.add(*chain.audioProcessors)
        }
        if (floating && encoding != C.ENCODING_PCM_FLOAT) {
            stages.add(FloatToIntegerPcmProcessor(encoding))
        } else if (!floating && encoding == C.ENCODING_PCM_16BIT && prepared.encoding != encoding) {
            stages.add(ToInt16PcmAudioProcessor())
        }
        val processors = stages.build()
        return if (processors.isEmpty()) null else AudioProcessingPipeline(processors).apply {
            configure(prepared)
            flush(AudioProcessor.StreamMetadata.DEFAULT)
        }.takeIf { it.isOperational }
    }

    override fun write(input: ByteBuffer, output: (ByteBuffer) -> Boolean): Boolean {
        if (!pumpSource(output)) return false
        val pipe = source ?: return process(input, output)
        pipe.queueInput(input)
        return pumpSource(output) && !input.hasRemaining()
    }

    override fun drain(trackEnd: Boolean, output: (ByteBuffer) -> Boolean): Boolean {
        if (!pumpSource(output)) return false
        source?.let { pipe ->
            if (!sourceEnding) {
                // 仅切歌或真正结束时丢弃编码器补齐的尾帧。
                if (trackEnd) trim?.configure(input)
                pipe.queueEndOfStream()
                sourceEnding = true
            }
            if (!pumpSource(output) || !pipe.isEnded) return false
        }
        return drainProcessing(output)
    }

    override fun changeSpeed(speed: PlaybackParameters, output: (ByteBuffer) -> Boolean): Boolean {
        chain.onSpeedChangeRequested(speed)
        // 仅排空变速段。裁剪尾帧和重采样右窗交给下一批输入，保持同一条源时间轴。
        if (!pumpSource(output) || !drainProcessing(output)) return false
        processing = processingPipeline(speed)
        processingEnding = false
        return true
    }

    private fun pumpSource(output: (ByteBuffer) -> Boolean): Boolean {
        if (processing?.let { pumpOutput(it, output) } == false) return false
        val pipe = source ?: return true
        while (true) {
            val bytes = pipe.output
            if (!bytes.hasRemaining()) return true
            if (!process(bytes, output)) return false
        }
    }

    private fun process(bytes: ByteBuffer, output: (ByteBuffer) -> Boolean): Boolean {
        if (!bytes.hasRemaining()) return true
        val before = bytes.position()
        val pipe = processing
        val written = if (pipe == null) output(bytes) else {
            pipe.queueInput(bytes)
            pumpOutput(pipe, output) && !bytes.hasRemaining()
        }
        preparedBytes += bytes.position() - before
        return written
    }

    private fun drainProcessing(output: (ByteBuffer) -> Boolean): Boolean {
        val pipe = processing ?: return true
        if (!processingEnding) {
            pipe.queueEndOfStream()
            processingEnding = true
        }
        return pumpOutput(pipe, output) && pipe.isEnded
    }

    private fun pumpOutput(pipe: AudioProcessingPipeline, output: (ByteBuffer) -> Boolean): Boolean {
        while (true) {
            val bytes = pipe.output
            if (!bytes.hasRemaining()) return true
            if (!output(bytes)) return false
        }
    }

    override fun reset() {
        source?.reset()
        processing?.reset()
    }

    override fun close() { source?.reset() }
}

internal object NativeDsp {
    init { System.loadLibrary("melora_dsp") }

    external fun indexBoundary(input: ByteArray, size: Int, depth: Int): Int
    external fun pack(input: ByteBuffer, offset: Int, size: Int, output: ByteBuffer, capacity: Int, width: Int): Int
    external fun create(rate: Int, channels: Int, speed: Float, pitch: Float, outputRate: Int, floats: Boolean): Long
    external fun createResampler(step: Int, phases: Int, channels: Int, symmetric: Boolean): Long
    // integerWidth 仅供重采样输入使用。0 沿用处理器本身的格式，负数表示大端整数。
    external fun queue(handle: Long, input: ByteBuffer?, offset: Int, size: Int, integerWidth: Int): Long
    external fun read(handle: Long, output: ByteBuffer, size: Int): Int
    external fun flush(handle: Long)
    external fun release(handle: Long)
    external fun createEffects(rate: Int, channels: Int, release: Double, damping: Double): Long
    external fun configureEffects(handle: Long, concert: Boolean, values: DoubleArray?, reset: Boolean): Boolean
    external fun processEffects(handle: Long, input: ByteBuffer, offset: Int, size: Int, output: ByteBuffer, width: Int): Int
    external fun releaseEffects(handle: Long)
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
    override val sourceDurationUs get() = pcm.sourceDurationUs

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
        // 关闭转换器前先送完滤波器尾帧。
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

    override fun changeSpeed(speed: PlaybackParameters, output: (ByteBuffer) -> Boolean): Boolean =
        flushPending(output) && pcm.changeSpeed(speed, output)

    private fun flushPending(output: (ByteBuffer) -> Boolean): Boolean {
        if (!pcmPending) return true
        if (!pcm.write(pcmOut, output)) return false
        pcmOut.clear()
        pcmPending = false
        return true
    }

    override fun reset() {
        converter.close()
        pcm.reset()
    }

    override fun close() {
        converter.close()
        pcm.close()
    }

    private companion object {
        const val DSD_CHUNK_BYTES = 16_384
        const val PCM_BUFFER_BYTES = 65_536
    }
}

/** 同一条 Blackman 窗 sinc 流水线。2/4/8 倍抽取沿用对称长滤波器，其余按采样率比复用各相位的系数。 */
@androidx.annotation.OptIn(UnstableApi::class)
private class PcmResampler(input: AudioProcessor.AudioFormat, private val outputRate: Int) : BaseAudioProcessor() {
    private val width = when (input.encoding) {
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT -> 4
        else -> 0
    }
    val readsIntegers get() = width != 0

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    private val divisor = gcd(input.sampleRate, outputRate)
    private val step = input.sampleRate / divisor
    private val phases = outputRate / divisor
    private val symmetric = canDecimatePcm(input.sampleRate, outputRate)
    private var handle = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat) =
        AudioProcessor.AudioFormat(outputRate, inputAudioFormat.channelCount, C.ENCODING_PCM_FLOAT)

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        if (handle != 0L) NativeDsp.flush(handle)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        if (readsIntegers && inputBuffer.remaining() % width != 0) {
            throw IndexOutOfBoundsException("Incomplete PCM sample")
        }
        if (handle == 0L) {
            handle = NativeDsp.createResampler(step, phases, inputAudioFormat.channelCount, symmetric)
            check(handle != 0L)
        }
        // Media3 对 16/32 位按缓冲区字序读取，24 位按字节解包。
        val signedWidth = if (inputBuffer.order() == ByteOrder.BIG_ENDIAN && width != 3) -width else width
        val source = if (inputBuffer.isDirect) inputBuffer else {
            // 堆输入借用输出区。queue 同步读完，随后 read 可以安全覆盖。
            replaceOutputBuffer(inputBuffer.remaining()).apply { put(inputBuffer).flip() }
        }
        convert(source, signedWidth)
    }

    override fun onQueueEndOfStream() {
        // 下游短写会重复触发结束信号。尾包交给 Media3 后立即释放，保留未读的输出。
        if (handle == 0L) return
        try {
            convert(null, 0)
        } finally {
            release()
        }
    }

    private fun convert(input: ByteBuffer?, signedWidth: Int) {
        val count = NativeDsp.queue(handle, input, input?.position() ?: 0, input?.remaining() ?: 0, signedWidth)
        val bytes = Math.toIntExact(count)
        check(bytes >= 0)
        input?.position(input.limit())
        if (bytes == 0) return
        val output = replaceOutputBuffer(bytes)
        check(NativeDsp.read(handle, output, bytes) == bytes)
        output.limit(bytes)
    }

    override fun onReset() = release()

    private fun release() {
        if (handle != 0L) NativeDsp.release(handle)
        handle = 0L
    }
}
