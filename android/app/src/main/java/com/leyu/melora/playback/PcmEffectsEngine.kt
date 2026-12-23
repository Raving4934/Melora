package com.leyu.melora.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private fun ParametricEq.Band.appliesAt(rate: Double): Boolean =
    enabled && gainDb != 0f && frequencyHz < rate * 0.5

/**
 * 单一软件音效链，仅由音频线程访问。系数在一段转场中保持固定，交叉淡化的是输出，
 * 不是滤波器系数。两组状态/延迟线在格式建立时一次分配，快速请求只覆盖下一个目标。
 */
internal class PcmEffectsEngine(
    val sampleRate: Int,
    val channelCount: Int,
    initialPreset: AudioEffects.Preset = AudioEffects.preset(AudioEffects.OFF),
) {
    init {
        require(sampleRate in 4_000..384_000)
        require(channelCount in 1..8)
    }

    private var current = Bank(sampleRate, channelCount)
    private var next = Bank(sampleRate, channelCount)
    private val currentFrame = FloatArray(channelCount)
    private val nextFrame = FloatArray(channelCount)
    private val transitionFrames = (sampleRate * 0.050).toInt().coerceAtLeast(2)
    private var transitionPosition = -1
    private var requested = initialPreset

    init { current.configure(initialPreset) }

    val settledPresetId: String?
        get() = current.preset.id.takeIf { transitionPosition < 0 && current.preset == requested }
    val isBypassed: Boolean get() = !current.active && settledPresetId != null

    fun request(preset: AudioEffects.Preset) {
        if (requested != preset) requested = preset
    }

    /** seek/真实格式变化才清理状态；普通预设点击不调用reset/flush。 */
    fun reset(preset: AudioEffects.Preset) {
        requested = preset
        current.configure(preset)
        transitionPosition = -1
    }

    /** 返回该帧是否含有效处理量。纯原声帧保留输入字节，包括淡化的两个端点。 */
    fun processFrame(input: FloatArray, output: FloatArray): Boolean {
        require(input.size >= channelCount && output.size >= channelCount)
        if (transitionPosition < 0 && current.preset != requested) {
            next.configure(requested)
            transitionPosition = 0
        }
        current.process(input, currentFrame)
        if (transitionPosition < 0) {
            currentFrame.copyInto(output, endIndex = channelCount)
            return current.active
        }
        next.process(input, nextFrame)
        val t = transitionPosition.toDouble() / (transitionFrames - 1)
        // 等幅而非等功率：同源、相关的两份音频相加不产生中点+3dB。
        val mix = t * t * (3.0 - 2.0 * t)
        for (channel in 0 until channelCount) {
            output[channel] = (currentFrame[channel] * (1.0 - mix) + nextFrame[channel] * mix).toFloat()
        }
        val processed = (current.active && mix < 1.0) || (next.active && mix > 0.0)
        transitionPosition++
        if (transitionPosition == transitionFrames) {
            val previous = current
            current = next
            next = previous
            transitionPosition = -1
        }
        return processed
    }

    companion object {
        /** 频响预览使用播放链的滤波系数和前级。限幅、混响等与输入信号有关的处理不计入。 */
        fun equalizerResponseDb(equalizer: ParametricEq, sampleRate: Int, frequenciesHz: DoubleArray): DoubleArray {
            if (!equalizer.active) return DoubleArray(frequenciesHz.size)
            val bank = Filters(sampleRate, 0)
            // 前级已是 dB，避免无滤波时经过 pow/log10 往返产生舍入误差。
            bank.configure(equalizer.copy(preampDb = 0f))
            return DoubleArray(frequenciesHz.size) { equalizer.preampDb + bank.response(frequenciesHz[it]) }
        }
    }

    private class Filters(sampleRate: Int, channels: Int) {
        private val rate = sampleRate.toDouble()
        private val filters = Array(ParametricEq.MAX_BANDS) { Biquad(channels) }
        private var filterCount = 0
        private var gain = 1.0
        val active get() = filterCount > 0 || gain != 1.0

        fun configure(eq: ParametricEq, normalization: Float = 1f) {
            filterCount = 0
            gain = 1.0
            if (eq.active) {
                if (eq.points.size > 1) configureVoicing(eq.points)
                else eq.points.singleOrNull()?.takeIf { it.appliesAt(rate) }?.let {
                    filters[filterCount++].configure(rate, it.frequencyHz.toDouble(), it.gainDb.toDouble(),
                        ParametricEq.Type.Peak, it.q.toDouble())
                }
                gain *= 10.0.pow(eq.preampDb / 20.0)
                for (band in eq.bands) {
                    if (band.type != ParametricEq.Type.Graphic && band.appliesAt(rate)) {
                        filters[filterCount++].configure(rate, band)
                    }
                }
            }
            gain *= normalization
        }

        private fun power(hz: Double): Double {
            val omega = 2.0 * PI * hz / rate
            val real = cos(omega)
            val imaginary = sin(omega)
            var power = gain * gain
            for (i in 0 until filterCount) power *= filters[i].powerAt(real, imaginary)
            return power
        }

        fun response(hz: Double) = 10.0 * log10(power(hz))

        fun process(sample: Double, channel: Int): Double {
            var value = sample * gain
            for (i in 0 until filterCount) value = filters[i].process(value, channel)
            return value
        }

        private fun configureVoicing(curve: List<ParametricEq.Band>) {
            // 相邻频点之间用架式滤波渐变，只实现一条音色曲线。
            gain = 10.0.pow(curve.first().gainDb / 20.0)
            for (i in 1 until curve.size) {
                val frequency = sqrt(curve[i - 1].frequencyHz.toDouble() * curve[i].frequencyHz)
                val delta = (curve[i].gainDb - curve[i - 1].gainDb).toDouble()
                if (frequency < rate * 0.45 && abs(delta) > 0.0001) {
                    // 两侧频点共同决定过渡斜率，默认值保持原有 S=0.8。
                    val q = sqrt(curve[i].q.toDouble() * curve[i - 1].q)
                    filters[filterCount++].configure(rate, frequency, delta, ParametricEq.Type.HighShelf, null, q)
                }
            }
            // 固定参考频谱的能量校准，不跟随歌曲起伏做AGC，也不再次扣除最高频段增益。
            // 每个对数频带等权，近似宽带音乐的谱分布；不是LUFS测量，单频响度仍应随EQ改变。
            val upperHz = minOf(12_000.0, rate * 0.45)
            var sum = 0.0
            for (i in 0 until 64) sum += power(60.0 * (upperHz / 60.0).pow((i + 0.5) / 64.0))
            gain /= sqrt(sum / 64.0)
        }

    }

    private class Bank(sampleRate: Int, private val channels: Int) {
        private val filters = Filters(sampleRate, channels)
        private val room = Room(sampleRate, channels)
        private val wetFrame = FloatArray(channels)
        private val peakRelease = 1.0 - exp(-1.0 / (sampleRate * 0.12))
        private val peakHoldFrames = (sampleRate * 0.015).toInt()
        private var peakGain = 1.0
        private var peakHold = 0
        var preset = AudioEffects.preset(AudioEffects.OFF)
            private set
        var active = false
            private set

        fun configure(preset: AudioEffects.Preset) {
            this.preset = preset
            peakGain = 1.0
            peakHold = 0
            if (preset.concert) room.clear()
            filters.configure(preset.equalizer, preset.normalizationGain)
            active = preset.concert || filters.active
        }

        fun process(input: FloatArray, output: FloatArray) {
            for (channel in 0 until channels) {
                val raw = input[channel]
                var sample = if (raw.isFinite()) raw.toDouble().coerceIn(-1.0, 1.0) else 0.0
                if (active) sample = filters.process(sample, channel)
                output[channel] = sample.toFloat()
            }
            if (preset.concert) {
                room.process(output, wetFrame)
                for (channel in 0 until channels) {
                    // 保留直接声，混响左右独立延迟形成空间，不再通过压低中置人声换宽度。
                    output[channel] = (output[channel] + wetFrame[channel] * 0.45f) * 0.9119215f
                }
            }
            if (active) {
                // EQ提升后的峰值用声道联动限幅，不逐采样切平波峰，也不按RMS自动抬高安静段。
                // 快速衰减 + 短保持 + 平滑释放，状态属于bank并参与已有交叉淡化；不引入延迟。
                var peak = 0.0
                for (channel in 0 until channels) {
                    if (!output[channel].isFinite()) output[channel] = 0f
                    peak = maxOf(peak, abs(output[channel].toDouble()))
                }
                val required = if (peak > 0.98) 0.98 / peak else 1.0
                if (required <= peakGain) {
                    peakGain = required
                    peakHold = peakHoldFrames
                } else if (peakHold > 0) {
                    peakHold--
                } else {
                    peakGain += (1.0 - peakGain) * peakRelease
                }
                for (channel in 0 until channels) output[channel] = (output[channel] * peakGain).toFloat()
            }
        }
    }

    /** RBJ 双二阶滤波器。转置 Direct Form II 的延迟状态按声道隔离。 */
    private class Biquad(channels: Int) {
        private var b0 = 1.0
        private var b1 = 0.0
        private var b2 = 0.0
        private var a1 = 0.0
        private var a2 = 0.0
        private val z1 = DoubleArray(channels)
        private val z2 = DoubleArray(channels)

        fun configure(rate: Double, band: ParametricEq.Band) {
            configure(rate, band.frequencyHz.toDouble(), band.gainDb.toDouble(), band.type, band.q.toDouble())
        }

        fun configure(rate: Double, frequency: Double, db: Double, type: ParametricEq.Type, q: Double?, pointQ: Double = 0.70710677f.toDouble()) {
            val a = 10.0.pow(db / 40.0)
            val omega = 2.0 * PI * frequency / rate
            val c = cos(omega)
            if (type == ParametricEq.Type.Peak) {
                val alpha = sin(omega) / (2.0 * checkNotNull(q))
                val d = 1.0 + alpha / a
                b0 = (1.0 + alpha * a) / d
                b1 = -2.0 * c / d
                b2 = (1.0 - alpha * a) / d
                a1 = b1
                a2 = (1.0 - alpha / a) / d
            } else {
                val sign = if (type == ParametricEq.Type.HighShelf) 1.0 else -1.0
                // 内建曲线沿用 S=0.8。导入和编辑的架式滤波共用 AutoEQ 的 Q 定义。
                val damp = if (q != null) 1.0 / q else sqrt((a + 1.0 / a) * 0.25 + 2.0) * (0.70710677f.toDouble() / pointQ)
                val beta = sqrt(a) * sin(omega) * damp
                val plus = a + 1.0
                val minus = a - 1.0
                val numerator = plus + sign * minus * c
                val denominator = plus - sign * minus * c
                val d = denominator + beta
                b0 = a * (numerator + beta) / d
                b1 = -2.0 * sign * a * (minus + sign * plus * c) / d
                b2 = a * (numerator - beta) / d
                a1 = 2.0 * sign * (minus - sign * plus * c) / d
                a2 = (denominator - beta) / d
            }
            z1.fill(0.0)
            z2.fill(0.0)
        }

        fun powerAt(cosOmega: Double, sinOmega: Double): Double {
            // 用复数模平方，避免低频/高采样率时展开多项式的大数相减精度损失。
            val cosDouble = 2.0 * cosOmega * cosOmega - 1.0
            val sinDouble = 2.0 * sinOmega * cosOmega
            val nr = b0 + b1 * cosOmega + b2 * cosDouble
            val ni = b1 * sinOmega + b2 * sinDouble
            val dr = 1.0 + a1 * cosOmega + a2 * cosDouble
            val di = a1 * sinOmega + a2 * sinDouble
            return (nr * nr + ni * ni) / (dr * dr + di * di)
        }

        fun process(input: Double, channel: Int): Double {
            val output = b0 * input + z1[channel]
            z1[channel] = b1 * input - a1 * output + z2[channel]
            z2[channel] = b2 * input - a2 * output
            // 极小尾数归零，避免长期静音时浮点次正规数拖慢音频线程。
            if (abs(z1[channel]) < 1e-24) z1[channel] = 0.0
            if (abs(z2[channel]) < 1e-24) z2[channel] = 0.0
            return output
        }
    }

    /** 四路阻尼反馈梳状线+两级全通扩散；内部归一化，不依赖系统aux会话。 */
    private class Room(sampleRate: Int, private val channels: Int) {
        private val feedback = 0.82
        // 四路梳状线按脉冲能量归一化；旧(1-feedback)/4仅对DC归一化，会把尾音压得过低。
        private val combGain = sqrt(1.0 - feedback * feedback) / 2.0
        private val damping = 1.0 - exp(-2.0 * PI * 4_000.0 / sampleRate)
        private val delays = arrayOf(0.0297, 0.0371, 0.0411, 0.0437, 0.0050, 0.0017)
        private val buffers = Array(channels * delays.size) { index ->
            val line = index % delays.size
            val channel = index / delays.size
            FloatArray(((delays[line] + (channel % 2) * 0.0007) * sampleRate).toInt().coerceAtLeast(1))
        }
        private val positions = IntArray(buffers.size)
        private val damped = DoubleArray(channels * 4)

        fun clear() {
            buffers.forEach { it.fill(0f) }
            positions.fill(0)
            damped.fill(0.0)
        }

        fun process(input: FloatArray, output: FloatArray) {
            for (channel in 0 until channels) {
                var sum = 0.0
                for (line in 0..3) {
                    val index = channel * 6 + line
                    val position = positions[index]
                    val delayed = buffers[index][position].toDouble()
                    val state = channel * 4 + line
                    damped[state] += damping * (delayed - damped[state])
                    buffers[index][position] = (input[channel] + feedback * damped[state]).toFloat()
                    positions[index] = (position + 1) % buffers[index].size
                    sum += delayed * combGain
                }
                for (line in 4..5) {
                    val index = channel * 6 + line
                    val position = positions[index]
                    val delayed = buffers[index][position].toDouble()
                    val value = delayed - 0.5 * sum
                    buffers[index][position] = (sum + 0.5 * value).toFloat()
                    positions[index] = (position + 1) % buffers[index].size
                    sum = value
                }
                output[channel] = sum.toFloat()
            }
        }
    }
}
