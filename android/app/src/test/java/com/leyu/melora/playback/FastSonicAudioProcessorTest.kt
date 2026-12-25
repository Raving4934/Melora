package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FastSonicAudioProcessorTest {
    private fun runProcessor(
        processor: AudioProcessor,
        source: ByteBuffer,
        format: AudioProcessor.AudioFormat,
        chunkFrames: Int = 1_024,
    ): ByteArray {
        assertEquals(format, processor.configure(format))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val out = ByteArrayOutputStream()
        val input = source.duplicate().order(ByteOrder.nativeOrder())
        val limit = input.limit()
        val chunkBytes = chunkFrames * format.bytesPerFrame
        while (input.position() < limit) {
            input.limit(minOf(limit, input.position() + chunkBytes))
            processor.queueInput(input)
            drain(processor, out)
        }
        processor.queueEndOfStream()
        var spins = 0
        while (!processor.isEnded) {
            drain(processor, out)
            check(++spins < 10_000) { "processor did not end" }
        }
        return out.toByteArray()
    }

    private fun drain(processor: AudioProcessor, out: ByteArrayOutputStream) {
        while (true) {
            val buf = processor.output
            if (!buf.hasRemaining()) return
            val chunk = ByteArray(buf.remaining())
            buf.get(chunk)
            out.write(chunk)
        }
    }

    private fun harmonicSample(frame: Int, rate: Int, phaseOffset: Double = 0.0): Double =
        0.22 * sin(2.0 * PI * 82.0 * frame / rate + phaseOffset) +
            0.18 * sin(2.0 * PI * 220.0 * frame / rate + phaseOffset) +
            0.16 * sin(2.0 * PI * 440.0 * frame / rate + phaseOffset) +
            0.10 * sin(2.0 * PI * 1_500.0 * frame / rate + phaseOffset) +
            0.05 * sin(2.0 * PI * 6_000.0 * frame / rate + phaseOffset)

    private fun makeAudio(rate: Int, channels: Int, encoding: Int, frames: Int): ByteBuffer {
        val bytesPerSample = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val buf = ByteBuffer.allocateDirect(frames * channels * bytesPerSample).order(ByteOrder.nativeOrder())
        for (frame in 0 until frames) {
            for (ch in 0 until channels) {
                val s = harmonicSample(frame, rate, if (ch % 2 == 0) 0.0 else 0.43)
                if (encoding == C.ENCODING_PCM_FLOAT) {
                    buf.putFloat(s.toFloat())
                } else {
                    buf.putShort((s * 28_000.0).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                }
            }
        }
        buf.flip()
        return buf
    }

    @Test
    fun matchesMedia3SonicBitForBitAt48kHzAndBelow() {
        val rates = listOf(8_000, 44_100, 48_000)
        val encodings = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)
        val speeds = listOf(0.5f, 0.75f, 1.1f, 1.25f, 1.5f, 2.0f, 3.0f)

        for (rate in rates) {
            val frames = rate / 2
            for (channels in 1..2) {
                for (encoding in encodings) {
                    val format = AudioProcessor.AudioFormat(rate, channels, encoding)
                    val input = makeAudio(rate, channels, encoding, frames)
                    for (speed in speeds) {
                        val ref = SonicAudioProcessor().apply { setSpeed(speed) }
                        val fast = FastSonicAudioProcessor().apply { setSpeed(speed) }
                        val expected = runProcessor(ref, input, format)
                        val actual = runProcessor(fast, input, format)
                        assertArrayEquals(
                            "rate=$rate ch=$channels enc=$encoding speed=$speed",
                            expected,
                            actual,
                        )
                        assertEquals(ref.getProcessedInputBytes(), fast.getProcessedInputBytes())
                        assertEquals(ref.getMediaDuration(1_000_000L), fast.getMediaDuration(1_000_000L))
                        assertEquals(ref.getPlayoutDuration(1_000_000L), fast.getPlayoutDuration(1_000_000L))
                        assertEquals(
                            ref.getDurationAfterProcessorApplied(1_000_000L),
                            fast.getDurationAfterProcessorApplied(1_000_000L),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun highRatePitchDetectionAndWaveformSmoothnessAcrossSampleRatesAndSpeeds() {
        val rates = listOf(88_200, 96_000, 176_400, 192_000, 352_800, 384_000)
        val speeds = listOf(0.75f, 1.1f, 1.5f, 2.0f)
        val encodings = listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)

        for (rate in rates) {
            val frames = rate / 4 // 250 ms per case keeps suite fast and exercises dozens of pitch periods
            val maxAllowedJump = (2.0 * PI * 6_000.0 / rate) * 0.8 + 0.08
            for (encoding in encodings) {
                val format = AudioProcessor.AudioFormat(rate, 2, encoding)
                val input = makeAudio(rate, 2, encoding, frames)
                for (speed in speeds) {
                    val fast = FastSonicAudioProcessor().apply { setSpeed(speed) }
                    val out = runProcessor(fast, input, format, chunkFrames = 2_048)
                    val outFrames = out.size / format.bytesPerFrame
                    val expectedFrames = frames / speed.toDouble()
                    assertEquals(
                        "rate=$rate enc=$encoding speed=$speed frames=$outFrames",
                        expectedFrames,
                        outFrames.toDouble(),
                        maxOf(64.0, expectedFrames * 0.03),
                    )
                    val bb = ByteBuffer.wrap(out).order(ByteOrder.nativeOrder())
                    var prevL = 0f
                    var maxJump = 0f
                    var energy = 0.0
                    for (i in 0 until outFrames) {
                        val l: Float
                        val r: Float
                        if (encoding == C.ENCODING_PCM_FLOAT) {
                            l = bb.getFloat(i * 8)
                            r = bb.getFloat(i * 8 + 4)
                        } else {
                            l = bb.getShort(i * 4) / 32_768f
                            r = bb.getShort(i * 4 + 2) / 32_768f
                        }
                        assertTrue("non-finite sample rate=$rate enc=$encoding speed=$speed", l.isFinite() && r.isFinite())
                        assertTrue("out-of-range sample $l / $r", abs(l) <= 1f && abs(r) <= 1f)
                        if (i > 0) maxJump = maxOf(maxJump, abs(l - prevL))
                        prevL = l
                        energy += l * l + r * r
                    }
                    val rms = kotlin.math.sqrt(energy / (outFrames * 2))
                    assertTrue("rate=$rate enc=$encoding speed=$speed rms=$rms", rms > 0.12)
                    assertTrue(
                        "rate=$rate enc=$encoding speed=$speed maxJump=$maxJump > $maxAllowedJump",
                        maxJump <= maxAllowedJump,
                    )
                }
            }
        }
    }

    @Test
    fun highRate192kAnd384kRunsMuchFasterThanMedia3Sonic() {
        for ((rate, maxMs) in listOf(192_000 to 200L, 384_000 to 300L)) {
            val format = AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT)
            val input = makeAudio(rate, 2, C.ENCODING_PCM_FLOAT, rate) // 1 second
            val ref = SonicAudioProcessor().apply { setSpeed(1.5f) }
            val fast = FastSonicAudioProcessor().apply { setSpeed(1.5f) }

            // Warmup JIT
            runProcessor(ref, input, format, chunkFrames = 4_096)
            runProcessor(fast, input, format, chunkFrames = 4_096)

            val refStart = System.nanoTime()
            runProcessor(ref, input, format, chunkFrames = 4_096)
            val refMs = (System.nanoTime() - refStart) / 1_000_000L

            val fastStart = System.nanoTime()
            runProcessor(fast, input, format, chunkFrames = 4_096)
            val fastMs = (System.nanoTime() - fastStart) / 1_000_000L

            assertTrue(
                "rate=$rate fast=${fastMs}ms must be < ${maxMs}ms (ref=${refMs}ms)",
                fastMs < maxMs,
            )
            assertTrue(
                "rate=$rate fast=${fastMs}ms must be faster than ref=${refMs}ms",
                fastMs < refMs,
            )
        }
    }

    @Test
    fun handlesSilenceFlushResetAndUnsupportedFormatsCleanly() {
        for (rate in listOf(48_000, 192_000)) {
            val format = AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT)
            val silence = ByteBuffer.allocateDirect((rate / 4) * format.bytesPerFrame).order(ByteOrder.nativeOrder())
            val fast = FastSonicAudioProcessor().apply { setSpeed(1.5f) }
            val out1 = runProcessor(fast, silence, format)
            assertTrue(out1.isNotEmpty() && out1.all { it == 0.toByte() })

            // Reuse after flush without changing format/speed
            val out2 = runProcessor(fast, silence, format)
            assertArrayEquals(out1, out2)

            fast.reset()
            assertFalse(fast.isActive)
        }

        val fast = FastSonicAudioProcessor()
        for (enc in listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)) {
            assertThrows(AudioProcessor.UnhandledAudioFormatException::class.java) {
                fast.configure(AudioProcessor.AudioFormat(48_000, 2, enc))
            }
        }
    }
}
