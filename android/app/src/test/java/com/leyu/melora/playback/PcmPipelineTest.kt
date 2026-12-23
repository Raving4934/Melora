package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class PcmPipelineTest {
    private fun render(
        encoding: Int, target: Int, data: ByteBuffer,
        speed: Float = 1f, delay: Int = 0, padding: Int = 0, end: Boolean = true,
        start: Boolean = true, maxWrite: Int = 37,
        rate: Int = 48000, outputRate: Int = rate, channels: Int = 1, chunkFrames: Int = 0,
    ): ByteBuffer {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding)
            .setSampleRate(rate).setChannelCount(channels).setEncoderDelay(delay).setEncoderPadding(padding).build()
        val effects = PcmEffectsAudioProcessor()
        val pipeline = PcmPipeline(AudioSink.AudioSinkConfig.Builder(format).build(), target, start,
            true, PlaybackParameters(speed), PlaybackAudioProcessorChain(effects), outputRate)
        val results = ByteArrayOutputStream()
        fun write(bytes: ByteBuffer): Boolean {
            val part = ByteArray(minOf(maxWrite, bytes.remaining()))
            bytes.get(part)
            results.write(part)
            return !bytes.hasRemaining()
        }
        var n = 0
        val limit = data.limit()
        while (data.position() < limit) {
            if (chunkFrames > 0) data.limit(minOf(limit, data.position() + chunkFrames * channels * Float.SIZE_BYTES))
            while (!pipeline.write(data, ::write)) check(++n < 50000)
        }
        while (!pipeline.drain(end, ::write)) check(++n < 50000)
        assertTrue(pipeline.drain(end, ::write))
        assertFalse(data.hasRemaining())
        pipeline.reset()
        return ByteBuffer.wrap(results.toByteArray()).order(ByteOrder.nativeOrder())
    }

    private fun data(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

    @Test fun highRateFallbackFiltersUltrasonicContentAndKeepsStereoAcrossPacketBoundaries() {
        val frames = 16_387
        val samples = data(frames * 8)
        fun tone(frame: Int, hz: Int) = (0.5 * sin(2 * PI * hz * frame / 384_000)).toFloat()
        repeat(frames) { samples.putFloat(tone(it, 20_000)).putFloat(tone(it, 133_000)) }
        for (factor in listOf(2, 4, 8)) {
            fun convert(chunk: Int) = render(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT,
                samples.apply { rewind() }, rate = 384_000, outputRate = 384_000 / factor,
                channels = 2, chunkFrames = chunk, maxWrite = if (chunk == 0) Int.MAX_VALUE else 37)
            val output = convert(17)
            assertArrayEquals(convert(0).array(), output.array())
            val count = (frames + factor / 2) / factor
            assertEquals(count * 8, output.remaining())
            for (i in 48 until count - 48) {
                assertEquals(tone(i * factor, 20_000), output.getFloat(i * 8), 0.0001f)
                assertEquals(0f, output.getFloat(i * 8 + 4), 0.00001f)
            }
        }
    }

    @Test fun highRateTrimUsesSourceFramesBeforeDecimationAndSpeed() {
        val frames = 35_280
        fun convert(speed: Float) = render(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT,
            data((frames + 137) * 3), rate = 352_800, outputRate = 176_400, delay = 101, padding = 36, speed = speed)
        assertEquals(frames / 2 * 3, convert(1f).remaining())
        assertEquals(frames / 3.0, convert(1.5f).remaining() / 3.0, 100.0)
        val pcm16 = render(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT,
            data(12).putShort(0, 16384), rate = 384_000, outputRate = 192_000)
        assertEquals(6, pcm16.remaining())
        assertTrue(pcm16.short > 7000)
        val original = ByteArray(1200) { (it * 37).toByte() }
        assertArrayEquals(original, render(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT,
            data(original.size).put(original).apply { flip() }, rate = 384_000).array())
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

    @Test fun nativeOutputFadesBackToExactSamplesWithoutReconfiguring() {
        for ((encoding, width) in listOf(C.ENCODING_PCM_16BIT to 2, C.ENCODING_PCM_24BIT to 3, C.ENCODING_PCM_32BIT to 4)) {
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding)
                .setSampleRate(48000).setChannelCount(2).build()
            val effects = PcmEffectsAudioProcessor()
            val pipe = PcmPipeline(AudioSink.AudioSinkConfig.Builder(format).build(), encoding,
                true, true, PlaybackParameters.DEFAULT, PlaybackAudioProcessorChain(effects))
            // 左右声道正负交替，低位不能经 Float32 往返丢失。
            val frame = ByteArray(2 * width).apply { this[0] = 2; this[width - 1] = 32; this[lastIndex] = -32 }
            val raw = ByteArray(3000 * frame.size) { frame[it % frame.size] }
            fun read(): ByteArray {
                val input = data(raw.size).put(raw).apply { flip() }
                val out = ByteArrayOutputStream()
                while (!pipe.write(input) { bytes ->
                    repeat(minOf(73, bytes.remaining())) { out.write(bytes.get().toInt()) }
                    !bytes.hasRemaining()
                }) check(out.size() <= raw.size)
                assertEquals(raw.size, out.size())
                return out.toByteArray()
            }
            assertArrayEquals(raw, read())
            effects.select(AudioEffects.preset("bass"))
            val changed = read()
            assertArrayEquals(frame, changed.copyOf(frame.size))
            assertFalse(raw.contentEquals(changed))
            effects.select(AudioEffects.preset(AudioEffects.OFF))
            val restored = read()
            val settled = 2399 * frame.size
            assertArrayEquals(raw.copyOfRange(settled, raw.size), restored.copyOfRange(settled, raw.size))
            assertArrayEquals(raw, read())
            pipe.reset()
        }
    }

    @Test fun nativeConversionPreservesLowBitsInFloatAndOnlyQuantizesAtFallback() {
        fun process(encoding: Int) = render(C.ENCODING_PCM_24BIT, encoding,
            data(6).put(1).put(0).put(0).put(0).put(0).put(64).apply { flip() })
        val floats = process(C.ENCODING_PCM_FLOAT)
        assertEquals(1f / 8_388_608, floats.float, 0f)
        assertEquals(0.5f, floats.float, 0.00001f)
        val shorts = process(C.ENCODING_PCM_16BIT)
        assertEquals(0, shorts.short.toInt())
        assertTrue(shorts.short.toInt() in 16383..16384)
    }

    @Test fun leavingSonicFadesOnlyFourMillisecondsOfRawPcmEvenWithShortWrites() {
        for ((encoding, width) in listOf(C.ENCODING_PCM_16BIT to 2, C.ENCODING_PCM_24BIT to 3,
            C.ENCODING_PCM_32BIT to 4, C.ENCODING_PCM_FLOAT to 4,
            C.ENCODING_PCM_16BIT_BIG_ENDIAN to 2, C.ENCODING_PCM_8BIT to 1)) {
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding)
                .setSampleRate(48000).setChannelCount(1).build()
            val config = AudioSink.AudioSinkConfig.Builder(format).build()
            val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor())
            val convert = encoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_8BIT
            val target = if (convert) C.ENCODING_PCM_FLOAT else encoding
            val fast = PcmPipeline(config, target, true, true, PlaybackParameters(1.5f), chain)
            fun discard(buffer: ByteBuffer): Boolean {
                buffer.position(buffer.limit())
                return true
            }
            assertTrue(fast.write(data(12007 * width), ::discard))
            chain.onSpeedChangeRequested(PlaybackParameters.DEFAULT)
            assertTrue(fast.drain(false, ::discard))
            val raw = PcmPipeline(config, target, false, true, PlaybackParameters.DEFAULT, chain)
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
        }
    }

    @Test fun changingOnlyPcmWidthForSpeedKeepsReverbUntilDiscontinuity() {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(C.ENCODING_PCM_24BIT)
            .setSampleRate(48000).setChannelCount(1).build()
        val config = AudioSink.AudioSinkConfig.Builder(format).build()
        val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor(AudioEffects.hall))
        val normal = PcmPipeline(config, C.ENCODING_PCM_24BIT, true, true, PlaybackParameters.DEFAULT, chain)
        fun consume(bytes: ByteBuffer): Boolean {
            bytes.position(bytes.limit())
            return true
        }
        assertTrue(normal.write(data(3000).put(2, 64), ::consume))
        val speed = PlaybackParameters(1.25f)
        chain.onSpeedChangeRequested(speed)
        assertTrue(normal.drain(false, ::consume))
        fun renderTail(): Boolean {
            val fast = PcmPipeline(config, C.ENCODING_PCM_24BIT, false, true, speed, chain)
            var audible = false
            fun collect(bytes: ByteBuffer): Boolean {
                while (bytes.hasRemaining()) if (bytes.get().toInt() != 0) audible = true
                return true
            }
            assertTrue(fast.write(data(36000), ::collect))
            assertTrue(fast.drain(false, ::collect))
            return audible
        }
        assertTrue(renderTail())
        chain.onDiscontinuity()
        assertFalse(renderTail())
    }

    @Test fun sonicKeepsSub16BitSignalAndDrainsOnce() {
        fun run(write: Int): ByteBuffer {
            val samples = data(48000 * 4)
            repeat(48000) { samples.putFloat(if (it % 100 < 50) 1e-6f else -1e-6f) }
            return render(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT, samples.apply { flip() },
                speed = 1.5f, maxWrite = write)
        }
        val output = run(101)
        assertArrayEquals(output.array(), run(Int.MAX_VALUE).array())
        val floats = output.asFloatBuffer()
        assertEquals(32000.0, floats.remaining().toDouble(), 200.0)
        var peak = 0f
        while (floats.hasRemaining()) peak = maxOf(peak, abs(floats.get()))
        assertTrue("peak=$peak", peak in 8e-7f..2e-6f)
    }
}
