package com.leyu.melora.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 只把当前被听到的四个包络值交给前台封面。音频线程不等待界面。 */
internal object CoverPulse {
    private val observers = Any()
    private var observerCount = 0
    @Volatile
    var audience: Any? = null
        private set
    private val activeOutput = AtomicReference<CoverPulseOutput?>()

    fun subscribe(): () -> Unit {
        synchronized(observers) {
            if (observerCount++ == 0) audience = Any()
        }
        var closed = false
        return {
            synchronized(observers) {
                if (!closed) {
                    closed = true
                    if (--observerCount == 0) audience = null
                }
            }
        }
    }

    fun attach(output: CoverPulseOutput) {
        activeOutput.set(output)
    }

    fun detach(output: CoverPulseOutput) {
        activeOutput.compareAndSet(output, null)
    }

    fun sample(out: FloatArray) {
        val reader = audience
        val levels = if (reader == null) 0 else activeOutput.get()?.sample(reader, pulseTimeMs()) ?: 0
        for (band in 0..3) out[band] = ((levels ushr (8 * band)) and 255) / 255f
    }
}

private fun pulseTimeMs() = (System.nanoTime() / 1_000_000L).toInt()

/** 时间轴与对应的 AudioOutput 一致，包括订阅前写入的帧。 */
internal class CoverPulseOutput(
    private val sampleRate: Int,
    private val channelCount: Int,
    private val encoding: Int,
    private val frameBytes: Int,
    private val timeMs: () -> Int = ::pulseTimeMs,
) {
    @Volatile
    private var analysis: WindowAnalysis? = null

    fun pause() {
        analysis?.clearPosition()
    }

    fun discard() {
        analysis = null
    }

    fun wrote(buffer: ByteBuffer, start: Int, previous: Long, reader: Any?) {
        if (reader == null) {
            if (analysis != null) discard()
            return
        }
        val count = buffer.position() - start
        if (count == 0) return
        // 跳过被分在两次非阻塞写入中的帧；仅检查本次实际写入的完整帧。
        val firstFrame = (previous + frameBytes - 1) / frameBytes
        val endFrame = (previous + count) / frameBytes
        if (firstFrame >= endFrame) return
        val capture = analysis?.takeIf { it.reader === reader } ?: WindowAnalysis(
            reader, sampleRate, channelCount, encoding, frameBytes,
        ).also { analysis = it }
        capture.append(buffer, start + (firstFrame * frameBytes - previous).toInt(), firstFrame, endFrame)
    }

    fun position(positionUs: Long, reader: Any) {
        if (positionUs >= 0) {
            analysis?.takeIf { it.reader === reader }?.position(positionUs, timeMs())
        }
    }

    fun sample(reader: Any, nowMs: Int): Int {
        val capture = analysis?.takeIf { it.reader === reader } ?: return 0
        val reading = capture.latest
        // 有意使用 Int 相减，经过单调毫秒计数回绕时也能算出短间隔。
        val age = nowMs - (reading ushr 32).toInt()
        return if (age in 0..120) reading.toInt() else 0
    }
}

private class WindowAnalysis(
    val reader: Any,
    private val sampleRate: Int,
    private val channelCount: Int,
    private val encoding: Int,
    private val frameBytes: Int,
) {
    // 以 20ms 为单位保存已提交的包络，约 5 秒覆盖软件输出缓冲。
    private val history = IntArray(256)
    private val windowIds = LongArray(history.size) { -1 }
    private val windowFrames = (sampleRate / 50).coerceAtLeast(1)
    private val stride = ((sampleRate + 31_999) / 32_000).coerceAtLeast(1)
    private val sampleBytes = frameBytes / channelCount
    private val bands = CoverFrequencyBands(sampleRate.toFloat() / stride, channelCount)
    private var currentWindow = -1L
    private var positionUs = -1L

    @Volatile
    var latest = 0L
        private set

    fun clearPosition() {
        positionUs = -1L
        latest = 0L
    }

    fun append(buffer: ByteBuffer, offset: Int, startFrame: Long, endFrame: Long) {
        val needsByteSwap = buffer.order() != ByteOrder.LITTLE_ENDIAN
        var frame = startFrame
        while (frame < endFrame) {
            val window = frame / windowFrames
            val boundary = (window + 1) * windowFrames
            if (currentWindow != window) {
                bands.clearEnergy()
                currentWindow = window
            }
            val end = minOf(boundary, endFrame)
            var sampled = ((frame + stride - 1) / stride) * stride
            var index = offset + ((sampled - startFrame) * frameBytes).toInt()
            while (sampled < end) {
                for (channel in 0 until channelCount) {
                    val value = buffer.pcmSample(index + channel * sampleBytes, encoding, needsByteSwap).toFloat()
                    bands.add(channel, if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f)
                }
                index += frameBytes * stride
                sampled += stride
            }
            if (end == boundary) {
                val slot = (window % history.size).toInt()
                history[slot] = bands.finish()
                windowIds[slot] = window
            }
            frame = end
        }
    }

    fun position(valueUs: Long, nowMs: Int) {
        // 播放头停住意味着正在缓冲或结束。保留上次采样时间，UI 端会令包络失效。
        if (valueUs <= positionUs) return
        positionUs = valueUs
        val frame = valueUs * sampleRate / 1_000_000L
        val index = frame / windowFrames
        val a = energy(index - 2)
        val b = energy(index - 1)
        val position = frame % windowFrames
        var interpolated = 0
        for (band in 0..3) {
            val shift = 8 * band
            val start = (a ushr shift) and 255
            val end = (b ushr shift) and 255
            val value = start + ((end - start) * position / windowFrames).toInt()
            interpolated = interpolated or (value shl shift)
        }
        latest = (nowMs.toLong() shl 32) or (interpolated.toLong() and 0xffff_ffffL)
    }

    private fun energy(window: Long): Int {
        if (window < 0) return 0
        val slot = (window % history.size).toInt()
        return if (windowIds[slot] == window) history[slot] else 0
    }
}

/** 双极点滤波与 RMS。先分声道计算能量，避免反相立体声被平均为零。 */
private class CoverFrequencyBands(private val sampleRate: Float, channels: Int) {
    private fun coefficient(frequency: Float): Float =
        (1.0 - exp(-2.0 * Math.PI * frequency / sampleRate)).toFloat()

    private val dcMix = coefficient(28f)
    private val bassMix = coefficient(155f)
    private val highMix = coefficient(2_800f.coerceAtMost(sampleRate * 0.35f))
    private val filter = FloatArray(channels * 7)
    private val energy = FloatArray(3)
    private val peaks = FloatArray(3)
    private val smooth = FloatArray(4)
    private var bassBaseline = 0f
    private var count = 0

    fun add(channel: Int, sample: Float) {
        val i = channel * 7
        val signal = sample - lowpass(i, sample, dcMix)
        val bassFirst = lowpass(i + 1, signal, bassMix)
        val bass = lowpass(i + 2, bassFirst, bassMix)
        val aboveBass = signal - bassFirst
        val midInput = aboveBass - lowpass(i + 3, aboveBass, bassMix)
        val midFirst = lowpass(i + 4, midInput, highMix)
        val middle = lowpass(i + 5, midFirst, highMix)
        val aboveMid = midInput - midFirst
        val high = aboveMid - lowpass(i + 6, aboveMid, highMix)

        energy[0] += bass * bass
        energy[1] += middle * middle
        energy[2] += high * high
        count++
    }

    fun clearEnergy() {
        energy.fill(0f)
        count = 0
    }

    fun finish(): Int {
        if (count == 0) return 0
        val floor = maxOf(0.026f, sqrt((energy[0] + energy[1] + energy[2]) / count) * 0.58f)
        var packed = 0
        for (band in 0..2) {
            val amplitude = (sqrt(energy[band] / count) - 0.0018f).coerceAtLeast(0f)
            peaks[band] = maxOf(amplitude, peaks[band] * 0.994f)
            val normalized = (amplitude / maxOf(floor, peaks[band])).coerceIn(0f, 1f)
            packed = packed or (smoothBand(band, normalized, 0.59f, 0.14f) shl (8 * band))
            if (band == 0) {
                val onset = ((normalized - bassBaseline) * 1.7f).coerceIn(0f, 1f)
                bassBaseline += (normalized - bassBaseline) * 0.18f
                packed = packed or (smoothBand(3, onset, 0.63f, 0.19f) shl 24)
            }
        }
        return packed
    }

    private fun smoothBand(band: Int, target: Float, attack: Float, decay: Float): Int {
        val delta = target - smooth[band]
        smooth[band] += delta * if (delta >= 0f) attack else decay
        return (255f * smooth[band]).roundToInt()
    }

    private fun lowpass(index: Int, value: Float, coefficient: Float): Float {
        val next = filter[index] + coefficient * (value - filter[index])
        filter[index] = next
        return next
    }
}
