package com.leyu.melora.playback

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverPulseTest {
    private val reader = Any()
    private var now = 1_000

    @Test fun envelopeFollowsPlayedFramesAndReadsOnlyTheBytesAcceptedByAudioTrack() {
        val pulse = output()
        val pcm = tone(0.50, 75.0, silenceUntil = 0.14)
        val raw = pcm.duplicate().let { ByteArray(it.remaining()).apply { it.get(this) } }
        val split = (0.11 * RATE).toInt() * 4 + 1
        write(pulse, pcm, bytes = split)
        assertEquals(0, sample(pulse, 0.5))
        assertEquals(split, pcm.position())
        assertEquals(raw.size, pcm.limit())
        assertEquals(ByteOrder.LITTLE_ENDIAN, pcm.order())

        write(pulse, pcm)
        assertEquals(0, sample(pulse, 0.12))
        assertTrue(level(sample(pulse, 0.21), 0) > 110)
        assertTrue(raw.contentEquals(pcm.duplicate().let {
            it.rewind()
            ByteArray(it.remaining()).apply { it.get(this) }
        }))
    }

    @Test fun spectralBandsSeparateBassMidsAndTrebleWithoutCancellingOppositeChannels() {
        val frequencies = listOf(62.0, 880.0, 10_100.0)
        for (rate in listOf(44_100, 48_000, 96_000)) {
            frequencies.forEachIndexed { band, frequency ->
                val pulse = output(rate)
                write(pulse, tone(0.4, frequency, rate = rate, reverseRight = true))
                val sample = sample(pulse, 0.3)
                val levels = (0..2).map { level(sample, it) }
                assertTrue("$rate Hz, $frequency Hz: $levels", levels[band] > 120)
                for (other in 0..2) if (other != band) {
                    assertTrue("$rate Hz, $frequency Hz: $levels", levels[band] > levels[other] + 70)
                }
            }
        }
    }

    @Test fun repeatedBassAttacksRaiseTheOnsetBandThenSettle() {
        val pulse = output()
        val pcm = tone(1.04, 65.0, gates = { it in 0.12..<0.48 || it >= 0.74 })
        write(pulse, pcm)
        assertEquals(0, level(sample(pulse, 0.11), 3))
        assertTrue(level(sample(pulse, 0.18), 3) > 100)
        assertTrue(level(sample(pulse, 0.44), 3) < 75)
        assertTrue(level(sample(pulse, 0.80), 3) > 100)
    }

    @Test fun aNewSubscriptionStartsAtTheCurrentWritePositionAndDoesNotReplayABufferedPulse() {
        val pulse = output()
        write(pulse, tone(0.3, 70.0), observer = null)
        assertEquals(0, sample(pulse, 0.2))
        write(pulse, tone(0.3, 70.0))
        assertEquals(0, sample(pulse, 0.27))
        assertTrue(level(sample(pulse, 0.53), 0) > 150)
        val newReader = Any()
        assertEquals(0, pulse.output.sample(newReader, now))
        write(pulse, tone(0.3, 70.0), observer = newReader)
        assertEquals(0, sample(pulse, 0.58, newReader))
        assertTrue(level(sample(pulse, 0.83, newReader), 0) > 150)
    }

    @Test fun aSeekInvalidatesTheEnvelopeWithOrWithoutAudioTrackFlush() {
        val pulse = output()
        write(pulse, tone(0.4, 70.0))
        assertTrue(sample(pulse, 0.25) != 0)
        pulse.output.discard()
        assertEquals(0, sample(pulse, 0.27))
        write(pulse, tone(0.4, 70.0))
        assertEquals(0, sample(pulse, 0.33))
        assertTrue(sample(pulse, 0.55) != 0)
        pulse.flush()
        assertEquals(0, sample(pulse, 0.52))
        write(pulse, tone(0.4, 70.0))
        assertTrue(sample(pulse, 0.17) != 0)
    }

    @Test fun pauseAndStalledPlaybackClearTheEnvelopeAndClockWrapDoesNotInvalidateFreshData() {
        val pulse = output()
        write(pulse, tone(0.4, 70.0))
        now = Int.MAX_VALUE - 40
        assertTrue(sample(pulse, 0.25) != 0)
        now += 75
        assertTrue(pulse.output.sample(reader, now) != 0)
        now += 90
        pulse.position(250_000, reader)
        assertEquals(0, pulse.output.sample(reader, now))
        assertTrue(sample(pulse, 0.26) != 0)
        pulse.output.pause()
        assertEquals(0, pulse.output.sample(reader, now))
        assertTrue(sample(pulse, 0.28) != 0)
    }

    @Test fun obsoleteOutputReleaseAndDuplicateUnsubscribeCannotClearTheCurrentOutput() {
        val closeFirst = CoverPulse.subscribe()
        val closeSecond = CoverPulse.subscribe()
        val sharedReader = checkNotNull(CoverPulse.audience)
        val old = output()
        val current = output(actualClock = true)
        val out = FloatArray(4)
        try {
            CoverPulse.attach(old.output)
            CoverPulse.attach(current.output)
            CoverPulse.detach(old.output)
            closeFirst()
            closeFirst()
            write(current, tone(0.4, 75.0), observer = sharedReader)
            current.position(270_000, sharedReader)
            CoverPulse.sample(out)
            assertTrue(out[0] > 0.5f)
        } finally {
            closeFirst()
            closeSecond()
            CoverPulse.detach(old.output)
            CoverPulse.detach(current.output)
        }
        CoverPulse.sample(out)
        assertTrue(out.all { it == 0f })
        val closeThird = CoverPulse.subscribe()
        try {
            assertNotSame(sharedReader, CoverPulse.audience)
        } finally {
            closeThird()
        }
    }

    @Test fun floatPcmReadsNativeSampleOrderWithoutChangingTheBuffer() {
        val pulse = output(channels = 1, encoding = C.ENCODING_PCM_FLOAT)
        val bytes = ByteBuffer.allocateDirect(RATE).order(ByteOrder.LITTLE_ENDIAN)
        repeat(RATE / 4) { i ->
            bytes.putFloat(if (i == 2) Float.NaN else 0.4f * sin(2 * PI * 70 * i / RATE).toFloat())
        }
        bytes.flip()
        val swapped = ByteOrder.BIG_ENDIAN
        bytes.order(swapped)
        write(pulse, bytes)
        assertEquals(swapped, bytes.order())
        assertTrue(level(sample(pulse, 0.2), 0) > 150)
    }

    @Test fun packedAndContainerPcmUseTheSamePulseAsStandardPcm() {
        val formats = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)
        val bands = formats.map { encoding ->
            val channels = 6
            val fixture = output(rate = 96_000, channels = channels, encoding = encoding)
            val format = fixture.frameBytes / channels
            val frames = 28_800
            val pcm = ByteBuffer.allocateDirect(frames * fixture.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
            repeat(frames) { i ->
                val sample = 0.6 * sin(2 * PI * 72 * i / 96_000)
                repeat(channels) { channel ->
                    val offset = (i * channels + channel) * format
                    // 模拟仅后环绕响起，验证不会漏掉前两声道以外的音频。
                    pcm.putPcmSample(offset, encoding, if (channel == 5) sample else 0.0)
                }
            }
            pcm.order(ByteOrder.BIG_ENDIAN)
            write(fixture, pcm)
            level(sample(fixture, 0.25), 0)
        }
        assertTrue(bands.all { it > 150 })
        assertTrue(checkNotNull(bands.maxOrNull()) - checkNotNull(bands.minOrNull()) <= 2)
    }

    private fun output(
        rate: Int = RATE,
        channels: Int = 2,
        encoding: Int = C.ENCODING_PCM_16BIT,
        actualClock: Boolean = false,
    ): PlayedOutput {
        val frameBytes = channels * when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            else -> 4
        }
        val clock = { now }
        val output = if (actualClock) CoverPulseOutput(rate, channels, encoding, frameBytes)
            else CoverPulseOutput(rate, channels, encoding, frameBytes, clock)
        return PlayedOutput(output, rate, frameBytes)
    }

    private class PlayedOutput(val output: CoverPulseOutput, val rate: Int, val frameBytes: Int) {
        var written = 0L

        fun position(us: Long, observer: Any) {
            output.position(minOf(us, (written / frameBytes) * 1_000_000L / rate), observer)
        }

        fun flush() {
            output.discard()
            written = 0L
        }
    }

    private fun write(
        pulse: PlayedOutput,
        pcm: ByteBuffer,
        bytes: Int = pcm.remaining(),
        observer: Any? = reader,
    ) {
        val start = pcm.position()
        pcm.position(start + bytes)
        pulse.output.wrote(pcm, start, pulse.written, observer)
        pulse.written += bytes
    }

    private fun sample(pulse: PlayedOutput, seconds: Double, observer: Any = reader): Int {
        pulse.position((seconds * 1_000_000).toLong(), observer)
        return pulse.output.sample(observer, now)
    }

    private fun level(energy: Int, index: Int) = (energy ushr (8 * index)) and 255

    private fun tone(
        duration: Double,
        frequency: Double,
        rate: Int = RATE,
        reverseRight: Boolean = false,
        silenceUntil: Double = 0.0,
        gates: (Double) -> Boolean = { true },
    ): ByteBuffer {
        val frames = (duration * rate).roundToInt()
        return ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(frames) { i ->
                val time = i.toDouble() / rate
                val sample = if (time >= silenceUntil && gates(time)) {
                    (0.45 * Short.MAX_VALUE * sin(2.0 * PI * frequency * time)).roundToInt()
                } else 0
                putShort(sample.toShort())
                putShort((if (reverseRight) -sample else sample).toShort())
            }
            flip()
        }
    }

    private companion object {
        const val RATE = 48_000
    }
}
