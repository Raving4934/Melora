package com.leyu.melora.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal val PCM_PROCESSING_RATES = 4_000..384_000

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
        require(sampleRate in PCM_PROCESSING_RATES)
        require(channelCount in 1..8)
    }

    private var current = Bank(sampleRate, channelCount)
    private var next = Bank(sampleRate, channelCount)
    private val channelBuf = DoubleArray(CHUNK_FRAMES)
    private val nextChunkBuf = FloatArray(CHUNK_FRAMES * channelCount)
    private val singleFrame = FloatArray(channelCount)
    private val transitionFrames = (sampleRate * 0.050).toInt().coerceAtLeast(2)
    private var transitionPosition = -1
    private var requested = initialPreset

    var modifiedStartFrame: Int = 0
        private set
    var modifiedEndFrame: Int = 0
        private set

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
        modifiedStartFrame = 0
        modifiedEndFrame = 0
    }

    /** 原地分块处理 interleaved float32 样本。返回本次是否改动了任何帧，范围见 modifiedStartFrame..modifiedEndFrame。 */
    fun processBlock(samples: FloatArray, frameCount: Int): Boolean {
        modifiedStartFrame = 0
        modifiedEndFrame = 0
        if (frameCount <= 0) return false
        var modStart = Int.MAX_VALUE
        var modEnd = 0
        var frameOffset = 0
        while (frameOffset < frameCount) {
            if (transitionPosition < 0 && current.preset != requested) {
                next.configure(requested, clearRoom = !current.preset.concert)
                transitionPosition = 0
            }
            if (transitionPosition < 0) {
                if (!current.active) break
                val chunk = minOf(frameCount - frameOffset, CHUNK_FRAMES)
                current.processBlock(samples, frameOffset * channelCount, chunk, channelBuf)
                if (frameOffset < modStart) modStart = frameOffset
                if (frameOffset + chunk > modEnd) modEnd = frameOffset + chunk
                frameOffset += chunk
            } else {
                val chunk = minOf(frameCount - frameOffset, CHUNK_FRAMES, transitionFrames - transitionPosition)
                val startSample = frameOffset * channelCount
                val sampleCount = chunk * channelCount
                samples.copyInto(nextChunkBuf, 0, startSample, startSample + sampleCount)
                // 大厅保持开启时，先淡化频响，再让同一套延迟线接续上一次输出。
                val keepRoom = current.preset.concert && next.preset.concert
                current.processBlock(samples, startSample, chunk, channelBuf, filtersOnly = keepRoom)
                next.processBlock(nextChunkBuf, 0, chunk, channelBuf, filtersOnly = keepRoom)
                val curActive = current.active
                val nxtActive = next.active
                val denom = (transitionFrames - 1).toDouble()
                for (i in 0 until chunk) {
                    val t = (transitionPosition + i).toDouble() / denom
                    // 等幅而非等功率：同源、相关的两份音频相加不产生中点+3dB。
                    val mix = t * t * (3.0 - 2.0 * t)
                    val inv = 1.0 - mix
                    val sBase = startSample + i * channelCount
                    val nBase = i * channelCount
                    for (channel in 0 until channelCount) {
                        samples[sBase + channel] = (samples[sBase + channel] * inv + nextChunkBuf[nBase + channel] * mix).toFloat()
                    }
                    if ((curActive && mix < 1.0) || (nxtActive && mix > 0.0)) {
                        val fIdx = frameOffset + i
                        if (fIdx < modStart) modStart = fIdx
                        if (fIdx + 1 > modEnd) modEnd = fIdx + 1
                    }
                }
                if (keepRoom) current.finishBlock(samples, startSample, chunk)
                transitionPosition += chunk
                if (transitionPosition == transitionFrames) {
                    if (keepRoom) next.takeRoomFrom(current)
                    val previous = current
                    current = next
                    next = previous
                    transitionPosition = -1
                }
                frameOffset += chunk
            }
        }
        return if (modStart < modEnd) {
            modifiedStartFrame = modStart
            modifiedEndFrame = modEnd
            true
        } else {
            false
        }
    }

    /** 返回该帧是否含有效处理量。纯原声帧保留输入字节，包括淡化的两个端点。 */
    fun processFrame(input: FloatArray, output: FloatArray): Boolean {
        require(input.size >= channelCount && output.size >= channelCount)
        if (transitionPosition < 0 && current.preset == requested && !current.active) {
            for (channel in 0 until channelCount) {
                val raw = input[channel]
                output[channel] = if (raw.isFinite()) raw.coerceIn(-1f, 1f) else 0f
            }
            return false
        }
        input.copyInto(singleFrame, endIndex = channelCount)
        val processed = processBlock(singleFrame, 1)
        singleFrame.copyInto(output, endIndex = channelCount)
        return processed
    }

    private class Filters(sampleRate: Int, private val channels: Int) {
        private val rate = sampleRate.toDouble()
        private val filters = Array(GraphicEq.frequencies.lastIndex) { Biquad(channels) }
        private var filterCount = 0
        private var gain = 1.0
        val active get() = filterCount > 0 || gain != 1.0

        fun configure(eq: GraphicEq) {
            filterCount = 0
            gain = 1.0
            if (!eq.active) return

            // 相邻频点之间用架式滤波渐变。
            val frequencies = GraphicEq.frequencies
            gain = 10.0.pow(eq.gains.first() / 20.0)
            for (i in 1 until frequencies.size) {
                val frequency = sqrt(frequencies[i - 1].toDouble() * frequencies[i])
                val delta = (eq.gains[i] - eq.gains[i - 1]).toDouble()
                if (frequency < rate * 0.45 && abs(delta) > 0.0001) {
                    filters[filterCount++].configure(rate, frequency, delta)
                }
            }
            // 以等权对数频带估算宽带能量，减少切换曲线造成的总体电平变化。
            val upperHz = minOf(12_000.0, rate * 0.45)
            var sum = 0.0
            for (i in 0 until 64) sum += power(60.0 * (upperHz / 60.0).pow((i + 0.5) / 64.0))
            gain /= sqrt(sum / 64.0)
        }

        private fun power(hz: Double): Double {
            val omega = 2.0 * PI * hz / rate
            val real = cos(omega)
            val imaginary = sin(omega)
            var power = gain * gain
            for (i in 0 until filterCount) power *= filters[i].powerAt(real, imaginary)
            return power
        }

        fun processBlock(samples: FloatArray, startSample: Int, count: Int, channelBuf: DoubleArray) {
            val chCount = channels
            val total = count * chCount
            if (!active) {
                val end = startSample + total
                for (i in startSample until end) {
                    val raw = samples[i]
                    samples[i] = if (raw.isFinite()) raw.coerceIn(-1f, 1f) else 0f
                }
                return
            }
            val lgain = gain
            val fCount = filterCount
            val fArr = filters
            for (ch in 0 until chCount) {
                var sIdx = startSample + ch
                for (i in 0 until count) {
                    val raw = samples[sIdx]
                    val clamped = if (raw >= -1f && raw <= 1f) raw.toDouble()
                    else if (raw.isFinite()) (if (raw > 1f) 1.0 else -1.0) else 0.0
                    channelBuf[i] = clamped * lgain
                    sIdx += chCount
                }
                for (f in 0 until fCount) {
                    fArr[f].processChannelBlock(channelBuf, count, ch)
                }
                sIdx = startSample + ch
                for (i in 0 until count) {
                    samples[sIdx] = channelBuf[i].toFloat()
                    sIdx += chCount
                }
            }
        }
    }

    private class Bank(sampleRate: Int, private val channels: Int) {
        private val filters = Filters(sampleRate, channels)
        private var room = Room(sampleRate, channels)
        private val peakRelease = 1.0 - exp(-1.0 / (sampleRate * 0.12))
        private val peakHoldFrames = (sampleRate * 0.015).toInt()
        private var peakGain = 1.0
        private var peakHold = 0
        var preset = AudioEffects.preset(AudioEffects.OFF)
            private set
        var active = false
            private set

        fun configure(preset: AudioEffects.Preset, clearRoom: Boolean = true) {
            this.preset = preset
            peakGain = 1.0
            peakHold = 0
            if (preset.concert && clearRoom) room.clear()
            filters.configure(preset.equalizer)
            active = preset.concert || filters.active
        }

        fun takeRoomFrom(previous: Bank) {
            val spare = room
            room = previous.room
            previous.room = spare
            peakGain = previous.peakGain
            peakHold = previous.peakHold
        }

        fun processBlock(
            samples: FloatArray, startSample: Int, count: Int, channelBuf: DoubleArray, filtersOnly: Boolean = false,
        ) {
            filters.processBlock(samples, startSample, count, channelBuf)
            if (!filtersOnly) finishBlock(samples, startSample, count)
        }

        fun finishBlock(samples: FloatArray, startSample: Int, count: Int) {
            if (preset.concert) {
                room.processBlock(samples, startSample, count)
            }
            if (active) {
                // EQ提升后的峰值用声道联动限幅，不逐采样切平波峰，也不按RMS自动抬高安静段。
                // 快速衰减 + 短保持 + 平滑释放，状态属于bank并参与已有交叉淡化；不引入延迟。
                var pGain = peakGain
                var pHold = peakHold
                val pRel = peakRelease
                val pHoldFrames = peakHoldFrames
                val chCount = channels
                var base = startSample
                for (i in 0 until count) {
                    var peak = 0.0
                    for (channel in 0 until chCount) {
                        val s = samples[base + channel]
                        if (!s.isFinite()) {
                            samples[base + channel] = 0f
                        } else {
                            val a = abs(s.toDouble())
                            if (a > peak) peak = a
                        }
                    }
                    val required = if (peak > 0.98) 0.98 / peak else 1.0
                    if (required <= pGain) {
                        pGain = required
                        pHold = pHoldFrames
                    } else if (pHold > 0) {
                        pHold--
                    } else {
                        pGain += (1.0 - pGain) * pRel
                    }
                    if (pGain != 1.0) {
                        for (channel in 0 until chCount) {
                            samples[base + channel] = (samples[base + channel] * pGain).toFloat()
                        }
                    }
                    base += chCount
                }
                peakGain = pGain
                peakHold = pHold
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

        fun configure(rate: Double, frequency: Double, db: Double) {
            val a = 10.0.pow(db / 40.0)
            val omega = 2.0 * PI * frequency / rate
            val c = cos(omega)
            // 架式滤波，过渡斜率 S=0.8。
            val beta = sqrt(a) * sin(omega) * sqrt((a + 1.0 / a) * 0.25 + 2.0)
            val plus = a + 1.0
            val minus = a - 1.0
            val numerator = plus + minus * c
            val denominator = plus - minus * c
            val d = denominator + beta
            b0 = a * (numerator + beta) / d
            b1 = -2.0 * a * (minus + plus * c) / d
            b2 = a * (numerator - beta) / d
            a1 = 2.0 * (minus - plus * c) / d
            a2 = (denominator - beta) / d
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

        fun processChannelBlock(buf: DoubleArray, count: Int, channel: Int) {
            val lb0 = b0
            val lb1 = b1
            val lb2 = b2
            val la1 = a1
            val la2 = a2
            var lz1 = z1[channel]
            var lz2 = z2[channel]
            for (i in 0 until count) {
                val input = buf[i]
                val output = lb0 * input + lz1
                lz1 = lb1 * input - la1 * output + lz2
                lz2 = lb2 * input - la2 * output
                buf[i] = output
            }
            // 每块结束归零极小尾数，避免长期静音时浮点次正规数拖慢音频线程。
            if (abs(lz1) < 1e-24) lz1 = 0.0
            if (abs(lz2) < 1e-24) lz2 = 0.0
            z1[channel] = lz1
            z2[channel] = lz2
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
        private val wetBuf = DoubleArray(CHUNK_FRAMES)

        fun clear() {
            buffers.forEach { it.fill(0f) }
            positions.fill(0)
            damped.fill(0.0)
        }

        fun processBlock(samples: FloatArray, startSample: Int, count: Int) {
            val chCount = channels
            val fb = feedback
            val cg = combGain
            val damp = damping
            val wet = wetBuf
            for (channel in 0 until chCount) {
                wet.fill(0.0, 0, count)
                val baseIndex = channel * 6
                val baseState = channel * 4
                for (line in 0..3) {
                    val index = baseIndex + line
                    val buf = buffers[index]
                    val len = buf.size
                    var pos = positions[index]
                    val state = baseState + line
                    var d = damped[state]
                    var sIdx = startSample + channel
                    for (i in 0 until count) {
                        val delayed = buf[pos].toDouble()
                        d += damp * (delayed - d)
                        buf[pos] = (samples[sIdx] + fb * d).toFloat()
                        if (++pos == len) pos = 0
                        wet[i] += delayed * cg
                        sIdx += chCount
                    }
                    positions[index] = pos
                    damped[state] = d
                }
                for (line in 4..5) {
                    val index = baseIndex + line
                    val buf = buffers[index]
                    val len = buf.size
                    var pos = positions[index]
                    for (i in 0 until count) {
                        val delayed = buf[pos].toDouble()
                        val sum = wet[i]
                        val value = delayed - 0.5 * sum
                        buf[pos] = (sum + 0.5 * value).toFloat()
                        if (++pos == len) pos = 0
                        wet[i] = value
                    }
                    positions[index] = pos
                }
                var sIdx = startSample + channel
                for (i in 0 until count) {
                    // 保留直接声，混响左右独立延迟形成空间，不再通过压低中置人声换宽度。
                    samples[sIdx] = (samples[sIdx] + wet[i].toFloat() * 0.45f) * 0.9119215f
                    sIdx += chCount
                }
            }
        }
    }

    private companion object {
        const val CHUNK_FRAMES = 512
    }
}
