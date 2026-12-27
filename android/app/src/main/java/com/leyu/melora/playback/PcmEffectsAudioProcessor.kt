package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal val PCM_PROCESSING_RATES = 4_000..384_000

/** 常驻Media3 PCM节点：主线程只发布目标，全部滤波/淡化状态留在音频线程。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PcmEffectsAudioProcessor(
    initialPreset: AudioEffects.Preset = AudioEffects.preset(AudioEffects.OFF),
    private val report: (AudioEffects.State) -> Unit = {},
) : BaseAudioProcessor() {
    private class Selection(val preset: AudioEffects.Preset)
    private val requestLock = Any()
    @Volatile private var selection = Selection(initialPreset)
    val requestedPreset get() = selection.preset
    // 仅由播放线程在输入处理结束后读取，未完成淡化时不确认目标音色。
    var renderedPreset: AudioEffects.Preset? = null
        private set
    @Volatile private var configured = false
    private var lastReported: AudioEffects.State? = null
    var retainHistoryOnNextFlush = false
    private var engine: EffectStream? = null

    fun select(preset: AudioEffects.Preset) = synchronized(requestLock) {
        val phase = lastReported?.phase
        if (preset == selection.preset && (phase == AudioEffects.Phase.Applied || phase == AudioEffects.Phase.Applying)) {
            return@synchronized
        }
        selection = Selection(preset)
        publish(selection, if (configured) AudioEffects.Phase.Applying else AudioEffects.Phase.Idle)
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding !in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT,
                C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT) ||
            inputAudioFormat.sampleRate !in PCM_PROCESSING_RATES || inputAudioFormat.channelCount !in 1..8) {
            publish(selection, AudioEffects.Phase.Failed, "不支持的PCM格式")
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        // 即使off也保持节点活动，预设热切不需要重建AudioSink/flush，off输出走原始字节复制。
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        renderedPreset = null
        val retainHistory = retainHistoryOnNextFlush
        retainHistoryOnNextFlush = false
        // Media3 Pipeline在reset时先flush；尚未配置/配置失败时不能用无效格式建立DSP。
        if (inputAudioFormat == AudioProcessor.AudioFormat.NOT_SET || inputAudioFormat != outputAudioFormat) {
            onReset()
            return
        }
        val request = selection
        val rate = inputAudioFormat.sampleRate
        val channels = inputAudioFormat.channelCount
        val current = engine
        if (current != null && current.sampleRate == rate && current.channelCount == channels) {
            // Sonic 切速仅重配时间拉伸器，同一 PCM 流的滤波器和混响应继续使用已有样本。
            if (!retainHistory) current.reset(request.preset)
        } else {
            current?.close()
            engine = EffectStream(rate, channels, request.preset)
        }
        configured = true
        publish(request, AudioEffects.Phase.Idle)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val request = selection
        try {
            val processor = checkNotNull(engine) { "PCM处理器尚未配置" }
            val frameBytes = inputAudioFormat.bytesPerFrame
            val totalBytes = inputBuffer.remaining()
            check(totalBytes % frameBytes == 0) { "PCM帧不完整" }
            val width = if (inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
                frameBytes / inputAudioFormat.channelCount
            } else if (inputBuffer.order() == ByteOrder.LITTLE_ENDIAN) 0 else -1
            val settled = processor.process(inputBuffer, replaceOutputBuffer(totalBytes), width, request.preset)
            renderedPreset = request.preset.takeIf { settled }
            publish(request, if (renderedPreset != null) {
                AudioEffects.Phase.Applied
            } else AudioEffects.Phase.Applying)
        } catch (error: RuntimeException) {
            renderedPreset = null
            publish(request, AudioEffects.Phase.Failed, error.message ?: "PCM音效处理失败")
            throw error
        }
    }

    override fun onReset() {
        renderedPreset = null
        retainHistoryOnNextFlush = false
        configured = false
        engine?.close()
        engine = null
        publish(selection, AudioEffects.Phase.Idle)
    }

    private fun publish(request: Selection, phase: AudioEffects.Phase, message: String? = null) = synchronized(requestLock) {
        // select与状态回报共用短锁，旧buffer完成不得把新请求覆盖为“已启用”。
        if (selection !== request) return@synchronized
        val next = AudioEffects.State(request.preset, phase, message)
        if (lastReported != next) {
            lastReported = next
            report(next)
        }
    }
}

/** 播放线程独占。常态原声不创建混响延迟线，只有切换时才传入新的滤波器系数。 */
@androidx.annotation.OptIn(UnstableApi::class)
private class EffectStream(
    val sampleRate: Int,
    val channelCount: Int,
    initial: AudioEffects.Preset,
) : AutoCloseable {
    private var handle = 0L
    private var target = initial
    private var sent = initial
    private var scratch = AudioProcessor.EMPTY_BUFFER

    fun reset(preset: AudioEffects.Preset) {
        target = preset
        sent = preset
        if (!preset.enabled) close() else if (handle != 0L) configure(true)
    }

    private fun configure(reset: Boolean) {
        // 再次选中正在淡入的目标时，仅撤销排队的曲线。同一手调 ID 可以有不同参数。
        val values = if (!reset && sent == target) null else sent.equalizer.coefficients(sampleRate.toDouble())
        check(NativeDsp.configureEffects(handle, sent.concert, values, reset))
    }

    fun process(input: ByteBuffer, output: ByteBuffer, width: Int, preset: AudioEffects.Preset): Boolean {
        if (handle == 0L) {
            if (!sent.enabled && sent == preset) {
                output.put(input).flip()
                return true
            }
            handle = NativeDsp.createEffects(sampleRate, channelCount,
                1.0 - exp(-1.0 / (sampleRate * 0.12)), 1.0 - exp(-2.0 * PI * 4_000.0 / sampleRate))
            configure(true)
        }
        if (sent != preset) {
            sent = preset
            configure(false)
        }
        val size = input.remaining()
        val source = if (input.isDirect) input else {
            if (scratch.capacity() < size) scratch = ByteBuffer.allocateDirect(size)
            scratch.clear()
            scratch.put(input).flip()
            scratch
        }
        val phase = NativeDsp.processEffects(handle, source, source.position(), size, output, width)
        check(phase >= 0)
        input.position(input.limit())
        output.limit(size)
        // 0 已完成，1 正在淡入，2 前一次淡入未结束且还有排队的请求。
        if (phase != 2) target = sent
        if (phase == 0 && !sent.enabled) close()
        return phase == 0
    }

    override fun close() {
        if (handle != 0L) NativeDsp.releaseEffects(handle)
        handle = 0L
    }
}

/** 保留 JVM 数学函数的舍入。首项是补偿增益，随后每段为 RBJ 的 b0/b1/b2/a1/a2。 */
private fun GraphicEq.coefficients(rate: Double): DoubleArray {
    if (!active) return doubleArrayOf(1.0)
    val frequencies = GraphicEq.frequencies
    val values = DoubleArray(1 + frequencies.lastIndex * 5)
    var n = 1
    for (i in 1 until frequencies.size) {
        val frequency = sqrt(frequencies[i - 1].toDouble() * frequencies[i])
        val delta = (gains[i] - gains[i - 1]).toDouble()
        if (frequency >= rate * 0.45 || abs(delta) <= 0.0001) continue
        val a = 10.0.pow(delta / 40.0)
        val omega = 2.0 * PI * frequency / rate
        val c = cos(omega)
        val beta = sqrt(a) * sin(omega) * sqrt((a + 1.0 / a) * 0.25 + 2.0)
        val plus = a + 1.0
        val minus = a - 1.0
        val numerator = plus + minus * c
        val denominator = plus - minus * c
        val d = denominator + beta
        values[n++] = a * (numerator + beta) / d
        values[n++] = -2.0 * a * (minus + plus * c) / d
        values[n++] = a * (numerator - beta) / d
        values[n++] = 2.0 * (minus - plus * c) / d
        values[n++] = (denominator - beta) / d
    }
    val gain = 10.0.pow(gains.first() / 20.0)
    val upperHz = minOf(12_000.0, rate * 0.45)
    var sum = 0.0
    for (i in 0 until 64) {
        val hz = 60.0 * (upperHz / 60.0).pow((i + 0.5) / 64.0)
        val omega = 2.0 * PI * hz / rate
        val c = cos(omega)
        val s = sin(omega)
        val c2 = 2.0 * c * c - 1.0
        val s2 = 2.0 * s * c
        var power = gain * gain
        for (j in 1 until n step 5) {
            val nr = values[j] + values[j + 1] * c + values[j + 2] * c2
            val ni = values[j + 1] * s + values[j + 2] * s2
            val dr = 1.0 + values[j + 3] * c + values[j + 4] * c2
            val di = values[j + 3] * s + values[j + 4] * s2
            power *= (nr * nr + ni * ni) / (dr * dr + di * di)
        }
        sum += power
    }
    values[0] = gain / sqrt(sum / 64.0)
    return values.copyOf(n)
}

/** 按既有字宽读取样本。观察播放数据时校正字节序，不改变缓冲区。 */
internal fun ByteBuffer.pcmSample(offset: Int, encoding: Int, swapBytes: Boolean = false): Double = when (encoding) {
    C.ENCODING_PCM_FLOAT -> if (swapBytes) Float.fromBits(Integer.reverseBytes(getInt(offset))).toDouble()
        else getFloat(offset).toDouble()
    C.ENCODING_PCM_16BIT -> pcmShort(offset, swapBytes) / 32768.0
    C.ENCODING_PCM_24BIT -> ((pcmShort(offset, swapBytes).toInt() and 65535) or
        (get(offset + 2).toInt() shl 16)) / 8388608.0
    C.ENCODING_PCM_32BIT -> getInt(offset).let { if (swapBytes) Integer.reverseBytes(it) else it } / 2147483648.0
    else -> error("无效的 PCM 编码 $encoding")
}

private fun ByteBuffer.pcmShort(offset: Int, swapBytes: Boolean): Short =
    getShort(offset).let { if (swapBytes) java.lang.Short.reverseBytes(it) else it }

internal fun ByteBuffer.putPcmSample(offset: Int, encoding: Int, sample: Double) {
    val safe = if (sample.isFinite()) sample else 0.0
    when (encoding) {
        C.ENCODING_PCM_FLOAT -> putFloat(offset, safe.toFloat())
        C.ENCODING_PCM_16BIT -> putShort(offset, (safe * 32768).roundToInt().coerceIn(-32768, 32767).toShort())
        C.ENCODING_PCM_24BIT -> {
            val value = (safe * 8388608).roundToInt().coerceIn(-8388608, 8388607)
            putShort(offset, value.toShort())
            put(offset + 2, (value shr 16).toByte())
        }
        C.ENCODING_PCM_32BIT -> putInt(offset, (safe * 2147483648.0).roundToInt())
        else -> error("无效的 PCM 编码 $encoding")
    }
}
