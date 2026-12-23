package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class PcmPipelineTest {
    private fun render(
        encoding: Int, target: Int, data: ByteBuffer, rate: Int = 48000,
        speed: Float = 1f, delay: Int = 0, padding: Int = 0, end: Boolean = true,
        gain: Float = 1f, start: Boolean = true, maxWrite: Int = 37,
    ): ByteBuffer {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding)
            .setSampleRate(48000).setChannelCount(1).setEncoderDelay(delay).setEncoderPadding(padding).build()
        val effects = PcmEffectsAudioProcessor()
        effects.setReplayGain(gain)
        val pipeline = PcmPipeline(AudioSink.AudioSinkConfig.Builder(format).build(), target, rate, start,
            gain != 1f || rate != 48000 || speed != 1f, PlaybackParameters(speed), PlaybackAudioProcessorChain(effects))
        val results = ByteArrayOutputStream()
        fun write(bytes: ByteBuffer): Boolean {
            val part = ByteArray(minOf(maxWrite, bytes.remaining()))
            bytes.get(part)
            results.write(part)
            return !bytes.hasRemaining()
        }
        var n = 0
        while (!pipeline.write(data, ::write)) check(++n < 50000)
        while (!pipeline.drain(end, ::write)) check(++n < 50000)
        assertTrue(pipeline.drain(end, ::write))
        assertFalse(data.hasRemaining())
        pipeline.reset()
        return ByteBuffer.wrap(results.toByteArray()).order(ByteOrder.nativeOrder())
    }

    private fun data(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

    @Test fun resamplingWarningRequiresAnExplicitSetOfDifferentRates() {
        assertFalse(intArrayOf().excludesRate(44100))
        assertFalse(intArrayOf(0).excludesRate(44100))
        assertFalse(intArrayOf(44100, 48000).excludesRate(44100))
        assertTrue(intArrayOf(48000, 96000).excludesRate(44100))
    }

    @Test fun reportedCapabilitiesKeepRatesAndEncodingsSeparateAndExcludeCompressedFormats() {
        assertEquals("", pcmCapabilities(intArrayOf(), intArrayOf(C.ENCODING_AC3)))
        assertEquals("44.1/48/96 kHz · 16 bit/Float32", pcmCapabilities(
            intArrayOf(96000, 48000, 44100, 0, 44100),
            intArrayOf(C.ENCODING_PCM_16BIT, C.ENCODING_AC3, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)))
    }

    @Test fun rawPcmIsByteExactAcrossShortWritesAndTrimOnlyRemovesSongPadding() {
        val bytes = ByteArray(4800) { (it * 197).toByte() }
        fun render24(start: Boolean, end: Boolean) = render(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT,
            data(bytes.size).put(bytes).apply { flip() }, delay = 73, padding = 137, start = start, end = end).array()
        assertArrayEquals(bytes.copyOfRange(73 * 3, bytes.size - 137 * 3), render24(true, true))
        assertArrayEquals(bytes.copyOfRange(73 * 3, bytes.size), render24(true, false))
        assertArrayEquals(bytes, render24(false, false))
        assertArrayEquals(bytes, render(C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT, data(bytes.size).put(bytes).apply { flip() }).array())
    }

    @Test fun digitalGainPreservesLowBitsInFloatAndOnlyQuantizesAtFallback() {
        fun process(encoding: Int) = render(C.ENCODING_PCM_24BIT, encoding,
            data(6).put(1).put(0).put(0).put(0).put(0).put(64).apply { flip() }, gain = 0.5f)
        val floats = process(C.ENCODING_PCM_FLOAT)
        assertEquals(1f / 16_777_216, floats.float, 0f)
        assertEquals(0.25f, floats.float, 0.00001f)
        val shorts = process(C.ENCODING_PCM_16BIT)
        assertEquals(0, shorts.short.toInt())
        assertTrue(shorts.short.toInt() in 8191..8192)
    }

    @Test fun leavingSonicFadesOnlyFourMillisecondsOfRawPcmEvenWithShortWrites() {
        for ((encoding, width) in listOf(C.ENCODING_PCM_16BIT to 2, C.ENCODING_PCM_24BIT to 3,
            C.ENCODING_PCM_32BIT to 4, C.ENCODING_PCM_FLOAT to 4,
            C.ENCODING_PCM_16BIT_BIG_ENDIAN to 2, C.ENCODING_PCM_8BIT to 1)) {
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding)
                .setSampleRate(48000).setChannelCount(1).build()
            val config = AudioSink.AudioSinkConfig.Builder(format).build()
            val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor())
            val fast = PcmPipeline(config, C.ENCODING_PCM_FLOAT, 48000, true, true, PlaybackParameters(1.5f), chain)
            fun discard(buffer: ByteBuffer): Boolean {
                buffer.position(buffer.limit())
                return true
            }
            assertTrue(fast.write(data(12007 * width), ::discard))
            chain.onSpeedChangeRequested(PlaybackParameters.DEFAULT)
            assertTrue(fast.drain(false, ::discard))
            val convert = encoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_8BIT
            val target = if (convert) C.ENCODING_PCM_FLOAT else encoding
            val raw = PcmPipeline(config, target, 48000, false, false, PlaybackParameters.DEFAULT, chain)
            val original = ByteArray(400 * width) { if (it % width == width - 1) 0x3f else 0x45 }
            val expected = render(encoding, target, data(original.size).put(original).apply { flip() }).array()
            val stride = if (convert) 4 else width
            val actual = ByteArrayOutputStream()
            for (part in listOf(original.copyOf(73 * width), original.copyOfRange(73 * width, original.size))) {
                val input = data(part.size).put(part).apply { flip() }
                while (!raw.write(input) { buffer ->
                    repeat(minOf(53, buffer.remaining())) { actual.write(buffer.get().toInt()) }
                    !buffer.hasRemaining()
                }) check(actual.size() <= expected.size)
            }
            val result = actual.toByteArray()
            if (convert) assertEquals(0f, ByteBuffer.wrap(result).order(ByteOrder.nativeOrder()).float, 0f)
            else assertArrayEquals(ByteArray(width), result.copyOf(width))
            assertArrayEquals(expected.copyOfRange(192 * stride, expected.size), result.copyOfRange(192 * stride, result.size))
            assertFalse(chain.fadingIn)
        }
    }

    @Test fun resampleSonicAndGainKeepSub16BitSignalAndDrainOnce() {
        fun run(write: Int): ByteBuffer {
            val samples = data(48000 * 4)
            repeat(48000) { samples.putFloat(if (it % 100 < 50) 1e-6f else -1e-6f) }
            return render(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT, samples.apply { flip() }, rate = 96000,
                speed = 1.5f, gain = 0.5f, maxWrite = write)
        }
        val output = run(101)
        assertArrayEquals(output.array(), run(Int.MAX_VALUE).array())
        val floats = output.asFloatBuffer()
        assertEquals(64000.0, floats.remaining().toDouble(), 200.0)
        var peak = 0f
        while (floats.hasRemaining()) peak = maxOf(peak, abs(floats.get()))
        assertTrue("peak=$peak", peak in 4e-7f..1e-6f)
    }
}
