package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** 有理数多相 FIR。以整数余数确定每个输出帧的相位，跨包保留滤波器两侧样本。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PcmSampleRateProcessor(private val targetRate: Int) : BaseAudioProcessor() {
    private var kernel = emptyArray<FloatArray>()
    private var samples = FloatArray(0)
    private var half = 0
    private var retained = 0
    private var phase = 0L
    private var ended = false

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (targetRate == inputAudioFormat.sampleRate) return AudioProcessor.AudioFormat.NOT_SET
        if (inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT || inputAudioFormat.sampleRate !in 4000..384000 ||
            targetRate !in setOf(44100, 48000, 96000)) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return AudioProcessor.AudioFormat(targetRate, inputAudioFormat.channelCount, C.ENCODING_PCM_FLOAT)
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        if (!isActive) return
        val rate = inputAudioFormat.sampleRate
        val ratio = minOf(1.0, targetRate.toDouble() / rate)
        half = ceil(48 / ratio).toInt()
        var a = rate
        var b = targetRate
        while (b != 0) { val remainder = a % b; a = b; b = remainder }
        // 常用采样率组合每个相位均有独立系数。非常规采样率限制表大小。
        val phases = minOf(512, targetRate / a)
        kernel = Array(phases + 1) { index ->
            val fraction = index.toDouble() / phases
            val cutoff = 0.94 * ratio
            var sum = 0.0
            val weights = FloatArray(half * 2) { tap ->
                val x = tap - half + 1 - fraction
                val angle = PI * x / half
                val window = 0.42 + 0.5 * cos(angle) + 0.08 * cos(2 * angle)
                val weight = window * if (x == 0.0) cutoff else sin(PI * x * cutoff) / (PI * x)
                sum += weight
                weight.toFloat()
            }
            for (i in weights.indices) weights[i] = (weights[i] / sum).toFloat()
            weights
        }
        retained = half - 1
        phase = 0
        ended = false
        samples = FloatArray(2 * half * inputAudioFormat.channelCount)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (inputBuffer.hasRemaining()) convert(inputBuffer)
    }

    override fun onQueueEndOfStream() {
        if (!ended) convert(null)
        ended = true
    }

    private fun convert(input: ByteBuffer?) {
        val channels = inputAudioFormat.channelCount
        val rate = inputAudioFormat.sampleRate
        val start = retained * channels
        val size = input?.remaining()?.div(Float.SIZE_BYTES) ?: (half * channels)
        if (start + size > samples.size) samples = samples.copyOf(start + size + half * 2 * channels)
        if (input == null) samples.fill(0f, start, start + size)
        else {
            input.asFloatBuffer().get(samples, start, size)
            input.position(input.limit())
        }
        retained += size / channels
        val limit = (retained - 2 * half + 1) * targetRate.toLong()
        // 只在曲尾将总帧数四舍五入，不能对每个输入包单独舍入。
        val count = ((limit - phase + (if (input == null) rate / 2 else rate - 1)) / rate).toInt()
        if (count <= 0) return
        val output = replaceOutputBuffer(count * channels * Float.SIZE_BYTES)
        repeat(count) {
            val frame = (phase / targetRate).toInt()
            val index = ((phase % targetRate * kernel.lastIndex + targetRate / 2) / targetRate).toInt()
            val weights = kernel[index]
            for (channel in 0 until channels) {
                var pos = frame * channels + channel
                var sum = 0.0
                for (weight in weights) {
                    sum += weight.toDouble() * samples[pos]
                    pos += channels
                }
                output.putFloat(sum.toFloat().coerceIn(-1f, 1f))
            }
            phase += rate
        }
        output.flip()
        val drop = (phase / targetRate).toInt()
        samples.copyInto(samples, 0, drop * channels, retained * channels)
        retained -= drop
        phase %= targetRate
    }
}
