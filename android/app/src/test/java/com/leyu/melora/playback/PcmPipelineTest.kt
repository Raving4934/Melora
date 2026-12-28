package com.leyu.melora.playback

import android.content.ContextWrapper
import android.media.AudioDeviceInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ToFloatPcmAudioProcessor
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import com.google.common.primitives.ImmutableIntArray
import com.leyu.melora.playback.local.MELORA_DSD_MIME_TYPE
import com.leyu.melora.playback.local.PcmTrackEnd
import com.leyu.melora.playback.local.outputFormat
import com.leyu.melora.playback.local.withPcmEnd
import com.leyu.melora.playback.usb.UsbDirectAudioOutput
import com.leyu.melora.playback.usb.UsbDirectAudioOutputTest.FakeBridge
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class PcmPipelineTest {
    @Test fun unalignedFloatBlocksMatchPcmQuantizationAtBoundaries() {
        for ((encoding, width) in listOf(C.ENCODING_PCM_16BIT to 2, C.ENCODING_PCM_24BIT to 3, C.ENCODING_PCM_32BIT to 4)) {
            val scale = 1L shl (width * 8 - 1)
            val half = 0.5f / scale
            val input = data(42).put(7)
            floatArrayOf(-2f, -1f, -half, 0f, half, 1f, 2f, Float.NaN, Float.NEGATIVE_INFINITY,
                Float.POSITIVE_INFINITY).forEach { input.putFloat(it) }
            input.flip().position(1)
            val values = longArrayOf(-scale, -scale, -1, 0, 1, scale - 1, scale - 1, 0, 0, 0)
            val expected = ByteArray(values.size * width) { (values[it / width] shr ((it % width) * 8)).toByte() }
            assertArrayEquals(expected, render(C.ENCODING_PCM_FLOAT, encoding, input, chunkFrames = 3, maxWrite = 1).array())
        }
    }

    private fun render(
        encoding: Int, target: Int, data: ByteBuffer,
        speed: Float = 1f, delay: Int = 0, padding: Int = 0, end: Boolean = true,
        start: Boolean = true, maxWrite: Int = 37,
        rate: Int = 48000, outputRate: Int = rate, channels: Int = 1, chunkFrames: Int = 0,
    ): ByteBuffer {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding)
            .setSampleRate(rate).setChannelCount(channels).setEncoderDelay(delay).setEncoderPadding(padding).build()
        val effects = PcmEffectsAudioProcessor()
        val pipeline = PcmPipeline(format, null, target, start,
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
            if (chunkFrames > 0) data.limit(minOf(limit, data.position() + chunkFrames * Util.getPcmFrameSize(encoding, channels)))
            while (!pipeline.write(data, ::write)) check(++n < 50000)
        }
        while (!pipeline.drain(end, ::write)) check(++n < 50000)
        assertTrue(pipeline.drain(end, ::write))
        assertFalse(data.hasRemaining())
        pipeline.reset()
        return ByteBuffer.wrap(results.toByteArray()).order(ByteOrder.nativeOrder())
    }

    private fun data(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

    @Test fun resampledIntegersMatchMedia3FloatsWithUnalignedAndShortWrites() {
        val formats = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_8BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN)
        for (encoding in formats) {
            val format = AudioProcessor.AudioFormat(96_000, 2, encoding)
            val size = 521 * format.bytesPerFrame
            for (input in listOf(data(size + 1), ByteBuffer.allocate(size + 1))) {
                input.put(ByteArray(size + 1).also { java.util.Random(17).nextBytes(it) })
                input.flip().position(1)
                val converter = ToFloatPcmAudioProcessor()
                converter.configure(format)
                converter.flush(AudioProcessor.StreamMetadata.DEFAULT)
                converter.queueInput(input)
                val expected = render(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT, converter.output,
                    rate = 96_000, outputRate = 48_000, channels = 2, maxWrite = 17)
                input.position(1)
                val actual = render(encoding, C.ENCODING_PCM_FLOAT, input,
                    rate = 96_000, outputRate = 48_000, channels = 2, chunkFrames = 23, maxWrite = 17)
                assertArrayEquals(expected.array(), actual.array())
            }
        }
    }

    @Test fun resamplingRejectsTruncatedIntegersBeforeConsumingInput() {
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)) {
            val input = data(13)
            assertThrows(IndexOutOfBoundsException::class.java) {
                render(encoding, C.ENCODING_PCM_FLOAT, input, rate = 96_000, outputRate = 48_000)
            }
            assertEquals(0, input.position())
        }
    }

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

    @Test fun resamplingKeepsTheSamePhaseAcrossShortWritesAndRoundsTheWholeDurationOnce() {
        val frames = 3_077
        val samples = data(frames * 8)
        repeat(frames) { samples.putFloat(((it * 3111 % 200) - 100) / 200f).putFloat(0f) }
        for ((source, target) in listOf(44_100 to 48_000, 96_000 to 44_100, 44_117 to 48_000)) {
            fun convert(chunk: Int) = render(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT,
                samples.apply { rewind() }, rate = source, outputRate = target, channels = 2,
                maxWrite = if (chunk == 0) Int.MAX_VALUE else 37, chunkFrames = chunk)
            val split = convert(37)
            assertArrayEquals("$source → $target", convert(0).array(), split.array())
            assertEquals((frames * target + source / 2) / source * 8, split.remaining())
            for (frame in 0 until split.remaining() / 8) assertEquals(0f, split.getFloat(frame * 8 + 4), 0f)
        }
        // 192 个源帧才够一个输出帧。已有一个滤波窗口仍不足半帧时，不能提前输出。
        for (size in listOf(65, 95, 96, 97)) {
            val output = render(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT,
                data(size * 4), rate = 768_000, outputRate = 4_000, chunkFrames = 7)
            assertEquals(if (size < 96) 0 else 4, output.remaining())
        }
    }

    @Test fun sinkKeepsTheResamplerWindowAndClockAcrossASpeedChange() {
        val outputRate = 48_000
        val firstFrames = 12_007
        val allFrames = 35_019
        val delay = 17
        val padding = 23
        val startUs = 2_000_000L
        val faster = PlaybackParameters(1.5f)
        val encoding = C.ENCODING_PCM_FLOAT
        for (rate in listOf(96_000, 44_117)) {
            val samples = data(allFrames * Float.SIZE_BYTES).apply {
                repeat(allFrames) { putFloat((0.35 + 0.12 * sin(2 * PI * 440 * it / rate)).toFloat()) }
                flip()
            }
            val resampled = render(encoding, encoding, samples.duplicate().order(samples.order()),
                delay = delay, padding = padding, rate = rate, outputRate = outputRate, chunkFrames = 257)
            RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
                playback.outputRate = outputRate
                val format = playback.config.format.buildUpon().setSampleRate(rate).setPcmEncoding(encoding)
                    .setEncoderDelay(delay).setEncoderPadding(padding).build()
                playback.sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
                val firstEnd = firstFrames * Float.SIZE_BYTES
                samples.limit(firstEnd)
                playback.write(samples, startUs)
                val cut = playback.bytes.size()
                assertTrue(cut in 1 until resampled.remaining())
                val remaining = data(resampled.remaining() - cut).apply {
                    put(resampled.array(), cut, resampled.remaining() - cut)
                    flip()
                }
                val expected = render(encoding, encoding, remaining, speed = faster.speed, rate = outputRate,
                    chunkFrames = 383)

                playback.sink.setPlaybackParameters(faster)
                samples.limit(samples.capacity())
                playback.write(samples, startUs + firstFrames * 1_000_000L / rate)
                playback.finish()
                val playedToCut = cut / Float.SIZE_BYTES * 1_000_000L / outputRate
                playback.playedUs = playedToCut
                assertEquals(startUs + playedToCut, playback.sink.getCurrentPositionUs(false))
                assertArrayEquals(resampled.array().copyOf(cut) + expected.array(), playback.bytes.toByteArray())
            }
        }
    }

    @Test fun equivalentChannelMasksReuseOutputButDifferentPositionsReopenIt() {
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            val mono = playback.config.format
            val mask = Util.getAudioTrackChannelConfig(mono.channelCount)
            val samples = ByteArray(960) { it.toByte() }
            // 同一个单声道，MP3 解码器可能省略掩码，AAC 则显式返回它。
            for ((index, layout) in listOf(Format.NO_VALUE, mask, Format.NO_VALUE).withIndex()) {
                val format = mono.buildUpon().setChannelMask(layout).build()
                playback.sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
                playback.write(data(samples.size).apply { put(samples).flip() }, index * 10_000L)
            }
            assertEquals(0, playback.releases)
            assertArrayEquals(samples + samples + samples, playback.bytes.toByteArray())
            val center = mono.buildUpon().setChannelMask(android.media.AudioFormat.CHANNEL_OUT_FRONT_CENTER).build()
            playback.sink.configure(AudioSink.AudioSinkConfig.Builder(center).build())
            playback.write(data(samples.size), 30_000L)
            assertEquals(1, playback.releases)
        }
    }

    @Test fun reopeningDuringAShortSpeedDrainStillWritesTheResamplerTail() {
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            playback.outputRate = 48_000
            val firstFrames = 12_007
            val secondFrames = 9_607
            val format = playback.config.format.buildUpon().setSampleRate(96_000)
                .setPcmEncoding(C.ENCODING_PCM_FLOAT).build()
            val sink = playback.sink
            sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
            sink.setPlaybackParameters(PlaybackParameters(1.25f))
            playback.write(data(firstFrames * Float.SIZE_BYTES), 0)

            sink.setPlaybackParameters(PlaybackParameters(1.5f))
            val second = data(secondFrames * Float.SIZE_BYTES)
            val secondUs = firstFrames * 1_000_000L / 96_000
            assertFalse(sink.handleBuffer(second, secondUs, 1))
            assertEquals(0, second.position())
            sink.setAudioSessionId(42)
            playback.write(second, secondUs)
            playback.finish()

            assertEquals(1, playback.releases)
            val expectedFrames = firstFrames / (2 * 1.25) + secondFrames / (2 * 1.5)
            assertEquals(expectedFrames, playback.bytes.size().toDouble() / Float.SIZE_BYTES, 3.0)
        }
    }

    @Test fun resamplingMatchesLegacyWindowAcrossThreeChannels() {
        // 从 fe33cecc 的 Kotlin 播放管线采样。覆盖窗首、流中和补零排空后的最后一帧。
        val cases = listOf(
            Triple(44_100, 567, floatArrayOf(
                -0.40696368f, -0.19539897f, -0.076580815f,
                0.11944563f, -0.02345966f, 0.17524919f,
                -0.038181208f, -0.24992064f, 0.11771339f,
                -0.28071275f, -0.050360736f, 0.11686641f,
            )),
            Triple(384_000, 65, floatArrayOf(
                -0.06469979f, 0.037552435f, -0.06752131f,
                0.019787915f, -0.017479574f, 0.013726596f,
                -0.034599733f, 0.034625854f, -0.034809656f,
                0.031440537f, -0.047133762f, 0.030007642f,
            )),
            Triple(44_117, 567, floatArrayOf(
                -0.40696368f, -0.19539897f, -0.076580815f,
                0.08727816f, 0.006188427f, 0.2088794f,
                0.024478326f, -0.34904474f, 0.06782837f,
                -0.2994476f, -0.1212047f, 0.15177214f,
            )),
        )
        val channels = 3
        val stride = channels * Float.SIZE_BYTES
        val input = data(1 + 521 * stride).put(3)
        repeat(521) { frame ->
            repeat(channels) { channel ->
                input.putFloat(((frame * 17 + channel * 7) % 31 - 15) / 32f)
            }
        }
        input.flip()
        for ((source, frames, expected) in cases) {
            val output = render(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT,
                input.apply { position(1) }, rate = source, outputRate = 48_000, channels = channels,
                chunkFrames = 7, maxWrite = 11)
            assertEquals("$source Hz", frames * stride, output.remaining())
            val positions = listOf(0, frames / 3, 2 * frames / 3, frames - 1)
            val actual = FloatArray(expected.size) {
                output.getFloat(positions[it / channels] * stride + it % channels * Float.SIZE_BYTES)
            }
            assertArrayEquals("$source Hz", expected, actual, 2e-7f)
        }
    }

    @Test fun resampledSeekDiscardsThePreviousFilterWindow() {
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            val format = playback.config.format.buildUpon().setSampleRate(768_000).build()
            val sink = playback.sink
            sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
            playback.write(data(129 * 2).putShort(128 * 2, 16_384), 0)
            val cut = playback.bytes.size()
            assertTrue(cut > 0)
            sink.flush()
            playback.write(data(131 * 2), 500_000)
            playback.finish()
            assertArrayEquals(ByteArray(132), playback.bytes.toByteArray().copyOfRange(cut, playback.bytes.size()))
        }
    }

    @Test fun systemPcmNegotiatesTheHighestProcessableRateInTheSourceFamily() {
        for (rate in listOf(352_800, 384_000, 705_600, 768_000)) {
            RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
                val format = playback.config.format.buildUpon().setSampleRate(rate).build()
                val sink = playback.sink
                val divisor = if (rate > 384_000) 2 else 1
                assertEquals(if (divisor == 2) AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
                    else AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(format))
                sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
                playback.write(data(8_192), 0)
                playback.finish()
                assertEquals(8_192 / divisor, playback.bytes.size())
                assertEquals(4_096L * 1_000_000 / rate, sink.getCurrentPositionUs(true))
                assertFalse(sink.supportsFormat(format.buildUpon().setSampleRate(768_001).build()))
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

    @Test fun repeatedDecoderConfigPreservesPartialTrimButReplayStartsFresh() {
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            val format = playback.config.format.buildUpon().setEncoderDelay(4096).setEncoderPadding(1152).build()
            val block = ByteArray(4096) { (it * 17).toByte() }
            val uid = Any()
            repeat(2) { pass ->
                val offset = pass * 1_000_000L
                playback.sink.setOutputStreamOffsetUs(offset)
                val config = AudioSink.AudioSinkConfig.Builder(format).setMediaPeriodId(MediaPeriodId(uid, pass.toLong())).build()
                repeat(4) { frame ->
                    if (frame < 2) playback.sink.configure(config.buildUpon().build())
                    playback.write(data(block.size).put(block).apply { flip() }, offset + frame * 2048L * 1_000_000 / 48_000)
                }
            }
            playback.finish()
            val trimmed = block + block.copyOf(2 * (2048 - 1152))
            assertArrayEquals(trimmed + trimmed, playback.bytes.toByteArray())
        }
    }

    @Test fun implicitSbrUsesDecodedFramesForBothTrimsOnlyAtDoubleRate() {
        val aac = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setCodecs("mp4a.40.2")
            .setSampleRate(24_000).setEncoderDelay(2048).setEncoderPadding(576).build()
        assertSame(aac, aac.outputFormat())
        assertSame(aac, aac.outputFormat(44_100))
        val he = aac.outputFormat(48_000)
        assertEquals(4096, he.encoderDelay)
        assertEquals(1152, he.encoderPadding)
        assertEquals(48_000, 26 * 2048 - he.encoderDelay - he.encoderPadding)
        val explicit = aac.buildUpon().setCodecs("mp4a.40.5").build()
        assertSame(explicit, explicit.outputFormat(48_000))
    }

    @Test fun pcmEndAccountsForCodecDelayOnceAndPreservesExistingTrims() {
        val header = "OpusHead".toByteArray() + byteArrayOf(1, 2, 56, 1) + ByteArray(7) // 312 帧
        val opus = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).setSampleRate(48_000)
            .setInitializationData(listOf(header)).build()
        val vorbis = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_VORBIS).setSampleRate(44_100).build()
        assertEquals(PcmTrackEnd(1_006_500, 6_500), opus.withPcmEnd(1_006_500).customData)
        assertEquals(PcmTrackEnd(1_000_000), vorbis.withPcmEnd(1_000_000).customData)
        val aac = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setCodecs("mp4a.40.2")
            .setSampleRate(48_000).setEncoderDelay(1024).build()
        assertEquals(PcmTrackEnd(1_021_333), aac.withPcmEnd(1_000_000).customData)
        val edited = aac.buildUpon().setSampleRate(96_000).setEncoderDelay(0).build()
        assertEquals(PcmTrackEnd(1_099_000), edited.withPcmEnd(1_099_000).customData)
        val padded = edited.buildUpon().setEncoderPadding(992).build()
        assertSame(padded, padded.withPcmEnd(1_099_000))
        val he = edited.buildUpon().setCodecs("mp4a.40.5").build()
        assertSame(he, he.withPcmEnd(1_099_000))
        assertSame(opus, opus.withPcmEnd(C.TIME_UNSET))
        assertSame(opus, opus.withPcmEnd(6_500))
        for (other in listOf(opus.buildUpon().setInitializationData(listOf(ByteArray(11))).build(),
            opus.buildUpon().setEncoderPadding(1).build(), vorbis.buildUpon().setCustomData("other").build())) {
            assertSame(other, other.withPcmEnd(1_006_500))
        }
    }

    @Test fun opusMatchesQueuedPacketsAcrossDecoderClocksAndSkippedInput() {
        val opus = DecoderOutputTimeline()
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            fun match(decodedUs: Long): Long {
                opus.prepare(decodedUs, 6_500, false, null, playback.sink)
                assertEquals(opus.packetUs, opus.outputUs)
                return opus.packetUs.also { opus.processed() }
            }
            for (secondUs in listOf(13_500L, 20_000L)) {
                for (i in 0..3) opus.queue(i * 20_000L)
                assertEquals(0L, match(0))
                assertEquals(20_000L, match(secondUs))
                assertEquals(28_000L, match(28_000))
                assertEquals(60_000L, match(secondUs + 40_000))
            }
        }
    }

    @Test fun mp3PrerollTrimsOnceAndDoesNotLeakIntoTheNextStream() {
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            val format = playback.config.format.buildUpon().setEncoderDelay(576).build()
            playback.sink.configure(playback.config)
            val clock = DecoderOutputTimeline()
            clock.reset(48_000)
            val lead = data(1152 * 2)
            clock.prepareMp3(36_000, 0, format, true, lead, playback.sink)
            assertTrue(clock.skip)
            assertFalse(lead.hasRemaining())
            clock.processed()

            val packet = data(1152 * 2).apply { position(16) }
            repeat(2) {
                clock.prepareMp3(59_000, 0, format, false, packet, playback.sink)
                assertFalse(clock.skip)
                assertEquals(48_000L, clock.outputUs)
                assertEquals(16 + 48 * 2, packet.position())
            }
            clock.reset(48_000)
            clock.prepareMp3(100_000, 100_000, format, false, packet, playback.sink)
            assertEquals(100_000L, clock.outputUs)
        }
    }

    @Test fun mp3SeekRoundsTheTrackPositionBeforeSubtractingTheDecodedPacket() {
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            val format = playback.config.format.buildUpon().setSampleRate(44_100).setChannelCount(2)
                .setEncoderDelay(576).build()
            playback.sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
            val clock = DecoderOutputTimeline()
            val offset = 10_123_456L
            // 第 76 包从 87552 帧开始，去掉编码延迟后为 86976 帧。1995 ms 对应 87979.5 帧。
            for ((targetUs, firstFrame) in listOf(1_994_999L to 87_979, 1_995_000L to 87_980, 1_995_001L to 87_980)) {
                clock.reset(offset + targetUs)
                val packet = data(16 + 1152 * 4).apply { position(16) }
                clock.prepareMp3(offset + 1_985_306, offset, format, true, packet, playback.sink)
                assertFalse(clock.skip)
                assertEquals(offset + targetUs, clock.outputUs)
                assertEquals("target=$targetUs", 16 + (firstFrame - 86_976) * 4, packet.position())
            }
        }
    }

    @Test fun opusSeekKeepsExactSamplesAcrossClocksAndShortWrites() {
        val offset = 10_000_000L
        val pcm = ByteArray((648 + 960) * 2) { (it * 137).toByte() }
        for (secondUs in listOf(993_500L, 1_000_000L)) {
            for (seekUs in listOf(981_000L, 993_500L, 994_000L, 999_000L)) {
                RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
                    val format = playback.config.format.buildUpon().setCustomData(PcmTrackEnd(1_006_500, 6_500)).build()
                    // 经过处理管线，首轮写入只接受 146 字节时，输入包本身已被读完。
                    playback.sink.setVolume(0f)
                    playback.sink.setOutputStreamOffsetUs(offset)
                    playback.sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
                    val opus = DecoderOutputTimeline()
                    opus.reset(offset + seekUs)
                    opus.queue(offset + 980_000)
                    opus.queue(offset + 1_000_000)
                    fun send(decodedUs: Long, from: Int, frames: Int) {
                        val packet = data(16 + frames * 2).apply {
                            position(16)
                            put(pcm, from * 2, frames * 2)
                            position(16)
                        }
                        fun prepare() = opus.prepare(offset + decodedUs, 6_500, decodedUs < seekUs, packet, playback.sink)
                        prepare()
                        if (opus.skip) {
                            assertFalse(packet.hasRemaining())
                        } else if (!playback.sink.handleBuffer(packet, opus.outputUs, 1)) {
                            assertFalse(packet.hasRemaining())
                            val timeUs = opus.outputUs
                            prepare()
                            assertFalse(opus.skip)
                            assertEquals(timeUs, opus.outputUs)
                            playback.write(packet, opus.outputUs)
                        }
                        opus.processed()
                    }
                    send(980_000, 0, 648)
                    send(secondUs, 648, 960)
                    playback.finish()
                    val start = ((seekUs - 980_000) * 48 / 1_000).toInt()
                    assertArrayEquals("seek=$seekUs pts=$secondUs",
                        pcm.copyOfRange(start * 2, 960 * 2), playback.bytes.toByteArray())
                }
            }
        }
    }

    @Test fun opusResetDiscardsPendingPacketAndRestartsTheFirstPacketClock() {
        val opus = DecoderOutputTimeline()
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            val format = playback.config.format.buildUpon().setCustomData(PcmTrackEnd(393_500, 2_500)).build()
            playback.sink.setOutputStreamOffsetUs(0)
            playback.sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
            // 第一次定位先送上一包。第二次定位直接从 390 ms 起，首包只剩 120 帧。
            opus.reset(390_000)
            opus.queue(385_000)
            opus.queue(390_000)
            opus.prepare(385_000, 2_500, true, data(240), playback.sink)
            assertTrue(opus.skip)
            opus.reset(390_000)
            opus.queue(390_000)
            val packet = data(240)
            opus.prepare(390_000, 2_500, false, packet, playback.sink)
            assertFalse(opus.skip)
            assertEquals(392_500L, opus.outputUs)
            playback.write(packet, opus.outputUs)
            playback.finish()
            assertEquals(48 * 2, playback.bytes.size())
        }
    }

    @Test fun opusTailKeepsPacketTimesAfterShortFirstPacketAndSkipsWholeTrailingPackets() {
        // 20 ms 一包，解码器已在首包移除 312 帧，第二包时间戳仍然是 20 ms。
        val pcm = ByteArray((648 + 2 * 960) * 2) { (it * 137).toByte() }
        val offset = 10_000_000L
        for (valid in listOf(1, 648, 649, 960, 1_607, 1_608, 1_609, 2_568)) {
            RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
                val end = PcmTrackEnd((valid + 312L) * 1_000_000 / 48_000, 6_500)
                val format = playback.config.format.buildUpon().setCustomData(end).build()
                playback.sink.setOutputStreamOffsetUs(offset)
                playback.sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
                var start = 0
                for ((i, frames) in listOf(648, 960, 960).withIndex()) {
                    val packet = data(16 + frames * 2).apply { position(16); put(pcm, start, frames * 2); position(16) }
                    playback.write(packet, offset + i * 20_000L)
                    start += frames * 2
                }
                playback.finish()
                assertArrayEquals("valid=$valid", pcm.copyOf(2 * valid), playback.bytes.toByteArray())
            }
        }
    }

    @Test fun aacTailUsesTheOutputStreamClockAndOriginalBufferPositionAcrossShortWrites() {
        // 48 kHz 单声道，最后一包从 1,002,666 us 开始。最后一个解码帧只有 896 个采样有效。
        val packet = ByteArray(2048) { (it * 197).toByte() }
        for ((endUs, valid) in listOf(1_000_000L to 0, 1_002_666L to 0, 1_021_333L to 896, 1_024_000L to 1024)) {
            RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
                val format = playback.config.format.buildUpon().setCustomData(PcmTrackEnd(endUs)).build()
                val offset = 10_000_000L
                playback.sink.setOutputStreamOffsetUs(offset)
                playback.sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
                val buffer = data(16 + packet.size).apply { position(16); put(packet); position(16) }
                playback.write(buffer, offset + 1_002_666L)
                playback.finish()
                assertArrayEquals(packet.copyOf(2 * valid), playback.bytes.toByteArray())
            }
        }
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
            val pipe = PcmPipeline(format, null, encoding,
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
            val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor())
            val convert = encoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_8BIT
            val target = if (convert) C.ENCODING_PCM_FLOAT else encoding
            val fast = PcmPipeline(format, null, target, true, true, PlaybackParameters(1.5f), chain)
            fun discard(buffer: ByteBuffer): Boolean {
                buffer.position(buffer.limit())
                return true
            }
            assertTrue(fast.write(data(12007 * width), ::discard))
            chain.onSpeedChangeRequested(PlaybackParameters.DEFAULT)
            assertTrue(fast.drain(false, ::discard))
            val raw = PcmPipeline(format, null, target, false, true, PlaybackParameters.DEFAULT, chain)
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

    @Test fun bitPerfectSegmentConsumesThePendingFadeWithoutChangingPcm() {
        val encoding = C.ENCODING_PCM_32BIT
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding)
            .setSampleRate(48_000).setChannelCount(1).build()
        val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor())
        val fast = PcmPipeline(format, null, encoding, true, true, PlaybackParameters(1.5f), chain)
        val fasterInput = data(12_007 * Int.SIZE_BYTES).apply { repeat(12_007) { putInt(0x5432_1001) }; flip() }
        fun discard(buffer: ByteBuffer): Boolean {
            buffer.position(buffer.limit())
            return true
        }
        assertTrue(fast.write(fasterInput, ::discard))
        chain.onSpeedChangeRequested(PlaybackParameters.DEFAULT)
        assertTrue(fast.drain(false, ::discard))
        fast.close()

        val samples = data(400 * Int.SIZE_BYTES).apply { repeat(400) { putInt(0x5432_1001) }; flip() }
        val expected = ByteArray(samples.remaining()).also { samples.duplicate().get(it) }
        for (effectsEnabled in listOf(false, true)) {
            val normal = PcmPipeline(format, null, encoding, false, effectsEnabled, PlaybackParameters.DEFAULT, chain)
            val bytes = ByteArrayOutputStream()
            samples.rewind()
            while (!normal.write(samples) { buffer ->
                val part = ByteArray(minOf(37, buffer.remaining()))
                buffer.get(part)
                bytes.write(part)
                !buffer.hasRemaining()
            }) check(bytes.size() < expected.size)
            assertArrayEquals(expected, bytes.toByteArray())
            normal.reset()
        }
    }

    @Test fun changingOnlyPcmWidthForSpeedKeepsReverbUntilDiscontinuity() {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(C.ENCODING_PCM_24BIT)
            .setSampleRate(48000).setChannelCount(1).build()
        val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor(AudioEffects.hall))
        val normal = PcmPipeline(format, null, C.ENCODING_PCM_24BIT, true, true, PlaybackParameters.DEFAULT, chain)
        fun consume(bytes: ByteBuffer): Boolean {
            bytes.position(bytes.limit())
            return true
        }
        assertTrue(normal.write(data(3000).put(2, 64), ::consume))
        val speed = PlaybackParameters(1.25f)
        chain.onSpeedChangeRequested(speed)
        assertTrue(normal.drain(false, ::consume))
        fun renderTail(): Boolean {
            val fast = PcmPipeline(format, null, C.ENCODING_PCM_24BIT, false, true, speed, chain)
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

    @Test fun sinkRetainsReverbForContinuousSpeedChangesAndClearsItForSeekAndTrackChange() {
        for (discontinuity in listOf("continuous", "seek", "track")) {
            RecordingSink(AudioEffects.hall).use { playback ->
                playback.write(data(1_000 * Short.SIZE_BYTES).putShort(0, 16_384), 0L)
                val cut = playback.bytes.size()
                when (discontinuity) {
                    "seek" -> playback.sink.flush()
                    "track" -> playback.sink.configure(playback.config)
                }
                playback.sink.setPlaybackParameters(PlaybackParameters(1.25f))
                playback.write(data(12_000 * Short.SIZE_BYTES), 20_833L)
                playback.finish()
                val tail = playback.bytes.toByteArray().drop(cut)
                assertTrue(discontinuity, tail.isNotEmpty())
                assertEquals(discontinuity, discontinuity == "continuous", tail.any { it != 0.toByte() })
            }
        }
    }

    @Test fun clockFollowsLargeTimestampStepsAfterDrainingTheOldSegmentOnlyOnce() {
        for (speed in listOf(1f, 1.25f, 2f)) {
            RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
                val sink = playback.sink
                sink.setPlaybackParameters(PlaybackParameters(speed))
                val format = playback.config.format.buildUpon().setEncoderDelay(240).setEncoderPadding(48).build()
                sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
                playback.write(data(5_040 * 2), 0)
                playback.write(data(4_800 * 2), 605_000)
                playback.write(data(4_848 * 2), 709_000) // 小幅时间戳抖动不能重置时钟。
                playback.finish()
                assertEquals(805_000L, sink.getCurrentPositionUs(true))
                assertEquals((14_400 / speed).toInt() * 2, playback.bytes.size())
            }
        }
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            playback.playedUs = 70_000
            playback.write(data(9_600), 900_000)
            playback.write(data(9_600), 50_000)
            assertEquals(970_000L, playback.sink.getCurrentPositionUs(false))
            assertEquals(0, playback.jumps)
            playback.playedUs = 100_000
            repeat(2) { assertEquals(50_000L, playback.sink.getCurrentPositionUs(false)) }
            assertEquals(1, playback.jumps)
            playback.playedUs = Long.MAX_VALUE
            playback.sink.handleDiscontinuity()
            playback.write(data(9_600), 160_000)
            playback.finish()
            assertEquals(260_000L, playback.sink.getCurrentPositionUs(true))
            assertEquals(2, playback.jumps)
            assertEquals(28_800, playback.bytes.size())
        }
    }

    @Test fun coverPulseUsesHardwarePositionAndClearsOnPausedSeekWithoutChangingPcm() {
        val unsubscribe = CoverPulse.subscribe()
        try {
            RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
                val sink = playback.sink
                val input = data(24_000 * 2)
                repeat(24_000) { i ->
                    val sample = if (i < 4_800) 0 else (16_000 * sin(2 * PI * 72 * i / 48_000)).toInt()
                    input.putShort(sample.toShort())
                }
                input.flip()
                val expected = ByteArray(input.remaining()).also { input.duplicate().get(it) }
                val levels = FloatArray(4)
                sink.play()
                playback.playedUs = 60_000L
                playback.write(input, 5_000_000L)
                assertEquals(5_060_000L, sink.getCurrentPositionUs(false))
                CoverPulse.sample(levels)
                assertTrue(levels.all { it == 0f })

                playback.playedUs = 220_000L
                assertEquals(5_220_000L, sink.getCurrentPositionUs(false))
                CoverPulse.sample(levels)
                assertTrue(levels[0] > 0.5f)
                assertArrayEquals(expected, playback.bytes.toByteArray())

                sink.pause()
                sink.flush()
                CoverPulse.sample(levels)
                assertTrue(levels.all { it == 0f })

                sink.play()
                playback.playedUs = 0L
                playback.write(data(24_000 * 2), 60_000_000L)
                playback.playedUs = 220_000L
                assertEquals(60_220_000L, sink.getCurrentPositionUs(false))
                CoverPulse.sample(levels)
                assertTrue(levels.all { it == 0f })
            }
        } finally {
            unsubscribe()
        }
    }

    @Test fun cancelledSpeedRequestDoesNotSmoothTheNaturalSonicTail() {
        fun render(revert: Boolean) = RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            val speed = PlaybackParameters(1.25f)
            playback.sink.setPlaybackParameters(speed)
            repeat(10) { block ->
                val input = data(9_600).apply { repeat(4_800) { putShort(10_000) }; flip() }
                playback.write(input, block * 100_000L)
                if (block == 2 && revert) {
                    playback.sink.setPlaybackParameters(PlaybackParameters.DEFAULT)
                    playback.sink.setPlaybackParameters(speed)
                }
            }
            playback.finish()
            playback.bytes.toByteArray()
        }
        assertArrayEquals(render(false), render(true))
    }

    @Test fun sinkKeepsTheFadeFromSonicToRawPcmAcrossShortWrites() {
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            playback.sink.setPlaybackParameters(PlaybackParameters(1.5f))
            playback.write(data(12_007 * Short.SIZE_BYTES), 0L)
            playback.sink.setPlaybackParameters(PlaybackParameters.DEFAULT)
            val raw = data(400 * Short.SIZE_BYTES)
            repeat(400) { raw.putShort(16_000) }
            raw.flip()
            playback.write(raw, 250_145L)
            playback.finish()

            val bytes = playback.bytes.toByteArray()
            val normalSpeed = ByteBuffer.wrap(bytes, bytes.size - raw.limit(), raw.limit())
                .slice().order(ByteOrder.nativeOrder()).asShortBuffer()
            assertEquals(0, normalSpeed[0].toInt())
            assertTrue(normalSpeed[96].toInt() in 1..15_999)
            for (frame in 192 until 400) assertEquals(16_000, normalSpeed[frame].toInt())
        }
    }

    @Test fun stalledAndroidOutputReleasesTempoTailWithoutConsumingTheNextInput() {
        assertStalledTempoRecovery(0)
    }

    @Test fun stalledAndroidOutputRecoversEvenWhenTheTempoTailFits() {
        // 旧轨仍有足够的缓冲空间接收这段尾帧，并稍有余量。
        assertStalledTempoRecovery(2_048)
    }

    private fun assertStalledTempoRecovery(writableBytes: Int) {
        for (mode in listOf("end", "track", "speed")) RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            val sink = playback.sink
            sink.setPlaybackParameters(PlaybackParameters(1.5f))
            playback.write(data(12_007 * 2), 0)
            playback.stalledWriteBytes = writableBytes
            if (mode == "end") {
                playback.playedUs = 0
                sink.playToEndOfStream()
                assertTrue(sink.isEnded)
                assertFalse(sink.hasPendingData())
            } else {
                if (mode == "track") sink.configure(playback.config)
                else sink.setPlaybackParameters(PlaybackParameters.DEFAULT)
                val next = data(9_600)
                assertFalse(mode, sink.handleBuffer(next, 250_145L, 1))
                assertEquals(mode, 0, next.position())
                assertEquals(mode, 1, playback.releases)
                playback.stalledWriteBytes = null
                playback.bytes.reset()
                playback.write(next, 250_145L)
                playback.finish()
                assertEquals(if (mode == "track") 6_400 else 9_600, playback.bytes.size())
            }
            assertEquals(mode, 1, playback.releases)
        }
    }

    @Test fun closedUsbDoesNotHoldSonicTailOrBlockTheNextStream() {
        for (failFirst in listOf(false, true)) RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            val bridge = FakeBridge(sampleRate = 48_000).apply { maxAcceptBytes = Int.MAX_VALUE }
            var failures = 0
            val usb = UsbDirectAudioOutput(bridge, 0, { failures++ }, { 0L })
            playback.nextOutput = usb
            val sink = playback.sink
            sink.setPlaybackParameters(PlaybackParameters(1.5f))
            playback.write(data(12_007 * 2), 0)
            if (failFirst) {
                bridge.returnDisconnect = true
                assertFalse(usb.write(data(2), 1, 0))
                assertEquals(1, failures)
            }
            bridge.closedFlag = true
            if (failFirst) {
                playback.write(data(12_007 * 2), 300_000)
                assertTrue(playback.bytes.size() > 0)
            } else {
                repeat(3) { sink.playToEndOfStream() }
                assertTrue(sink.isEnded)
                assertEquals(0, playback.bytes.size())
            }
            assertTrue(bridge.closed)
            assertFalse(bridge.eosSignaled)
            assertFalse(bridge.flushed)
            assertFalse(sink.hasPendingData())
        }
    }

    @Test fun inputPreservesNativeIntegerWidthAndMapsMonoOnlyForStereoOutput() {
        val decoded = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(96_000)
            .setPcmEncoding(C.ENCODING_PCM_24BIT).setChannelCount(2).build()
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)) {
            val pcm = decoded.buildUpon().setPcmEncoding(encoding).build()
            val input = PlaybackInput(AudioSink.AudioSinkConfig.Builder(pcm).build())
            assertTrue(input.exact)
            assertSame(pcm, input.preferredPcm(wide = true))
            assertEquals(if (encoding == C.ENCODING_PCM_16BIT) encoding else C.ENCODING_PCM_FLOAT,
                input.preferredPcm(wide = false).pcmEncoding)
            assertNull(input.mappingFor(2))
        }
        val right = ImmutableIntArray.of(1)
        val remapped = PlaybackInput(AudioSink.AudioSinkConfig.Builder(decoded).setOutputChannelMapping(right).build())
        assertFalse(remapped.exact)
        assertEquals(1, remapped.preferredPcm(wide = true).channelCount)
        assertEquals(right, remapped.mappingFor(1))
        assertEquals(ImmutableIntArray.of(1, 1), remapped.mappingFor(2))
    }

    @Test fun directDsdHandoffSplitsUnplayedBytesAtTheOriginalInputBoundaries() {
        val format = Format.Builder().setSampleMimeType(MELORA_DSD_MIME_TYPE).setSampleRate(352_800).setChannelCount(2).build()
        fun input() = PlaybackInput(AudioSink.AudioSinkConfig.Builder(format).build())
        val a = input()
        val b = input()
        val timeline = OutputTimeline(format.sampleRate, 2) { fail("提前发送了位置跳变") }
        timeline.mark(20_000, 1f, false, a)
        timeline.written = 14_112
        assertEquals(30_000L, timeline.mediaTime(10_000))
        timeline.mark(5_000_000, 1f, false, b)
        timeline.written += 7_056
        timeline.mark(9_000_000, 1f, true, b)
        timeline.written += 8
        val bytes = ByteArray(14_120) { it.toByte() }
        val tail = ArrayDeque<DsdTail>()
        timeline.prependDsd(bytes, tail)
        assertEquals(listOf(a, b, b), tail.map { it.request })
        assertEquals(listOf(30_000L, 5_000_000L, 9_000_000L), tail.map { it.timeUs })
        assertEquals(listOf(false, false, true), tail.map { it.jump })
        assertEquals(listOf(7_056, 7_056, 8), tail.map { it.bytes.remaining() })
        val restored = ByteBuffer.allocate(bytes.size)
        tail.forEach { restored.put(it.bytes) }
        assertArrayEquals(bytes, restored.array())
    }

    @Test fun sinkBoundsSessionSpeedBeforeTheFirstWriteWithoutRoundingValidTempo() {
        RecordingSink(AudioEffects.preset(AudioEffects.OFF)).use { playback ->
            val sink = playback.sink
            for ((request, speed) in listOf(
                PlaybackParameters(0.01f) to 0.5f,
                PlaybackParameters(5f) to 2f,
                PlaybackParameters(1.25f, 0.01f) to 1.25f,
                PlaybackParameters(0.75f) to 0.75f,
                PlaybackParameters(1.25f) to 1.25f,
            )) {
                sink.setPlaybackParameters(request)
                assertEquals(PlaybackParameters(speed), sink.playbackParameters)
                playback.write(data(9_600), 0)
                playback.finish()
                assertEquals((9_600 / speed).toInt(), playback.bytes.size())
                playback.bytes.reset()
                sink.flush()
            }
        }
    }

    private fun wiredSink(tasks: ArrayDeque<Runnable>) = RecordingSink(
        AudioEffects.preset(AudioEffects.OFF), WiredTrackRelease({ true }, { true }) { task, _ -> tasks.add(task) },
    )

    @Test fun wiredSeekDefersFlushWithoutStartingOldAudioOrConsumingNewFrames() {
        wiredSink(ArrayDeque()).use { playback ->
            val sink = playback.sink
            sink.play()
            playback.write(data(400), 0)
            sink.pause()
            sink.flush()
            sink.play()
            val next = data(400)
            playback.nowMs = 89
            assertFalse(sink.handleBuffer(next, 500_000, 1))
            assertEquals(0, next.position())
            assertEquals(1, playback.plays)
            assertEquals(0, playback.flushes)
            playback.nowMs++
            playback.write(next, 500_000)
            assertEquals(1, playback.flushes)
            assertEquals(2, playback.plays)
            assertEquals(0, playback.releases)
            sink.pause()
            sink.flush()
            sink.flush()
            playback.nowMs += 90
            playback.write(data(400), 0)
            assertEquals(2, playback.flushes)
            assertEquals(2, playback.plays)
            assertEquals(0, playback.releases)
        }
    }

    @Test fun wiredHandoffKeepsFirstPacketUntilTheOldOutputCloses() {
        val pending = ArrayDeque<Runnable>()
        wiredSink(pending).use { playback ->
            val sink = playback.sink
            sink.play()
            playback.write(data(400), 0)
            sink.pause()
            sink.releaseStream()
            sink.flush()
            sink.play()
            val next = data(400)
            fun blocked() {
                assertFalse(sink.handleBuffer(next, 0, 1))
                assertEquals(0, next.position())
            }
            blocked()
            assertEquals(0, playback.releases)
            pending.removeFirst().run()
            assertEquals(1, playback.releases)
            blocked()
            playback.released.removeFirst().onReleased()
            blocked()
            playback.nowMs = 32
            playback.write(next, 0)
            assertEquals(800, playback.bytes.size())
            assertTrue(pending.isEmpty())
        }
    }

    @Test fun wiredHandoffProtectsLowerRateCandidatesBeforeNegotiatingOutput() {
        for ((source, accepted) in listOf(
            352_800 to 176_400, 384_000 to 192_000, 705_600 to 88_200, 768_000 to 96_000,
        )) {
            val pending = ArrayDeque<Runnable>()
            val wired = WiredTrackRelease({ true }, { it == accepted }) { task, delay ->
                assertEquals(90L, delay)
                pending.add(task)
            }
            RecordingSink(AudioEffects.preset(AudioEffects.OFF), wired).use { playback ->
                val sink = playback.sink
                fun configure(rate: Int) {
                    val format = playback.config.format.buildUpon().setSampleRate(rate).build()
                    sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
                }
                configure(192_000)
                sink.play()
                playback.write(data(400), 0)
                sink.pause()
                sink.releaseStream()
                sink.flush()
                configure(source)
                playback.maxOutputRate = accepted
                sink.play()
                val next = data(8_192)
                assertFalse(sink.handleBuffer(next, 0, 1))
                assertEquals(0, playback.releases)
                playback.nowMs = 90
                pending.removeFirst().run()
                playback.released.removeFirst().onReleased()
                playback.nowMs = 121
                assertFalse(sink.handleBuffer(next, 0, 1))
                assertEquals(0, next.position())
                playback.nowMs++
                playback.write(next, 0)
                playback.finish()
                assertEquals(400 + 8_192 / (source / accepted), playback.bytes.size())
                assertEquals(1, playback.releases)
            }
        }
    }

    @Test fun wiredShutdownReleasesOnceEvenIfThePendingTaskRunsLate() {
        val pending = ArrayDeque<Runnable>()
        val playback = wiredSink(pending)
        playback.write(data(400), 0)
        playback.sink.releaseStream()
        playback.close()
        assertTrue(playback.providerReleased)
        pending.removeFirst().run()
        assertEquals(1, playback.releases)
    }

    @Test fun wiredHandoffRecoversAfterAsyncReleaseFailureAndSkipsAnEndedTrack() {
        val pending = ArrayDeque<Runnable>()
        wiredSink(pending).use { playback ->
            val sink = playback.sink
            playback.write(data(400), 0)
            playback.failRelease = true
            sink.releaseStream()
            sink.flush()
            pending.removeFirst().run()
            assertTrue(playback.sinkError is IllegalStateException)
            playback.failRelease = false
            playback.write(data(400), 0)
            playback.finish()
            sink.releaseStream()
            playback.released.removeFirst().onReleased()
            assertTrue(pending.isEmpty())
            assertEquals(2, playback.releases)
        }
    }

    @Test fun leavingWiredHifiWaitsOnlyForTheRegularReleaseCallback() {
        // 常规采样率或 USB 独占接管（不再申请 Android 音轨）。
        for (rate in listOf(44_100, 48_000, null)) {
            val pending = ArrayDeque<Runnable>()
            val wired = WiredTrackRelease({ true }, { it == 96_000 }) { task, _ -> pending.add(task) }
            RecordingSink(AudioEffects.preset(AudioEffects.OFF), wired).use { playback ->
                playback.write(data(400), 0)
                playback.sink.releaseStream()
                assertFalse(wired.ready(96_000, 0))
                assertEquals(0, playback.releases)
                assertFalse(wired.ready(rate, 0))
                assertEquals(1, playback.releases)
                playback.released.removeFirst().onReleased()
                assertTrue(wired.ready(rate, 0))
                pending.removeFirst().run()
                assertEquals(1, playback.releases)
            }
        }
    }

    @Test fun unwiredOutputsAndRejectedPostsCannotBlockTheNextTrack() {
        var selected = false
        val wired = WiredTrackRelease({ selected }, { selected }) { _, _ -> check(selected); false }
        RecordingSink(AudioEffects.preset(AudioEffects.OFF), wired).use { playback ->
            repeat(2) {
                playback.write(data(400), 0)
                playback.sink.releaseStream()
                playback.sink.flush()
                assertEquals(it + 1, playback.releases)
                if (selected) {
                    playback.released.removeFirst().onReleased() // 旧路由的迟到回调
                    assertFalse(wired.ready(96_000, 0))
                    playback.released.removeFirst().onReleased()
                }
                assertTrue(wired.ready(96_000, 32))
                selected = true
            }
        }
    }

    @Test fun failedTrackReleaseDetachesOldOutputAndStillClosesProvider() {
        val playback = RecordingSink(AudioEffects.hall)
        val sink = playback.sink
        sink.setPlaybackParameters(PlaybackParameters(1.5f))
        playback.write(data(9_600), 0)
        playback.failRelease = true
        assertThrows(IllegalStateException::class.java) { sink.release() }
        assertEquals(AudioSink.CURRENT_POSITION_NOT_SET, sink.getCurrentPositionUs(false))
        assertTrue(playback.providerReleased)
        sink.reset()
        assertEquals(1, playback.releases)
    }

    @Test fun failedResetCanReopenWithoutReplayingTheOldTempoTail() {
        RecordingSink(AudioEffects.hall).use { playback ->
            val sink = playback.sink
            sink.setPlaybackParameters(PlaybackParameters(1.5f))
            playback.write(data(9_600).putShort(9_598, 24_000), 0)
            playback.failRelease = true
            assertThrows(IllegalStateException::class.java) { sink.reset() }
            playback.failRelease = false
            playback.bytes.reset()
            sink.configure(playback.config)
            playback.write(data(9_600), 0)
            playback.finish()
            assertEquals(1, playback.releases)
            assertEquals(6_400, playback.bytes.size())
            assertTrue(playback.bytes.toByteArray().all { it == 0.toByte() })
        }
    }

    private class RecordingSink(preset: AudioEffects.Preset, private val wired: WiredTrackRelease? = null) : AutoCloseable {
        private val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(48_000).setChannelCount(1).setPcmEncoding(C.ENCODING_PCM_16BIT).build()
        val config = AudioSink.AudioSinkConfig.Builder(format).build()
        val bytes = ByteArrayOutputStream()
        var nextOutput: AudioOutput? = null
        var outputRate: Int? = null
        var maxOutputRate = Int.MAX_VALUE
        var stalledWriteBytes: Int? = null
        var failRelease = false
        var plays = 0
        var flushes = 0
        var nowMs = 0L
        var jumps = 0
        var sinkError: Exception? = null
        val released = ArrayDeque<AudioOutput.Listener>()
        var releases = 0
        var providerReleased = false
        var playedUs = Long.MAX_VALUE
        private val outputs = object : AudioOutputProvider {
            override fun getFormatSupport(config: AudioOutputProvider.FormatConfig) =
                AudioOutputProvider.FormatSupport.Builder()
                    .setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()
            override fun addListener(listener: AudioOutputProvider.Listener) = Unit
            override fun removeListener(listener: AudioOutputProvider.Listener) = Unit
            override fun release() { providerReleased = true }

            override fun getOutputConfig(spec: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
                if (spec.format.sampleRate > maxOutputRate) throw AudioOutputProvider.ConfigurationException("unsupported rate")
                return AudioOutputProvider.OutputConfig.Builder()
                    .setEncoding(spec.format.pcmEncoding).setSampleRate(outputRate ?: spec.format.sampleRate)
                    .setChannelMask(Util.getAudioTrackChannelConfig(spec.format))
                    .setBufferSize(8_192).setAudioSessionId(spec.audioSessionId)
                    .setAudioAttributes(spec.audioAttributes).build()
            }

            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig) =
                nextOutput?.also { nextOutput = null } ?: recordingOutput(config)

            private fun recordingOutput(config: AudioOutputProvider.OutputConfig) = object : AudioOutput {
                override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
                    val budget = stalledWriteBytes
                    if (budget == 0) return false
                    val chunk = ByteArray(minOf(budget ?: 146, buffer.remaining()))
                    buffer.get(chunk)
                    bytes.write(chunk)
                    if (budget != null) stalledWriteBytes = budget - chunk.size
                    return !buffer.hasRemaining()
                }
                override fun getAudioSessionId() = config.audioSessionId
                override fun getSampleRate() = config.sampleRate
                override fun getPositionUs() = playedUs
                override fun getBufferSizeInFrames() = 4_096L
                override fun getPlaybackParameters() = PlaybackParameters.DEFAULT
                override fun isOffloadedPlayback() = false
                override fun isStalled() = stalledWriteBytes != null
                override fun play() { plays++ }
                override fun pause() = Unit
                override fun stop() = Unit
                override fun flush() { flushes++ }
                override fun release() {
                    releases++
                    check(!failRelease) { "track release failed" }
                    if (wired != null) released.add(callback)
                }
                override fun setVolume(volume: Float) = Unit
                private lateinit var callback: AudioOutput.Listener
                override fun addListener(listener: AudioOutput.Listener) { callback = listener }
                override fun removeListener(listener: AudioOutput.Listener) = Unit
                override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
                override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
                override fun setOffloadEndOfStream() = Unit
                override fun attachAuxEffect(effectId: Int) = Unit
                override fun setAuxEffectSendLevel(level: Float) = Unit
                override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) = Unit
            }
        }
        private val effects = PcmEffectsAudioProcessor(preset)
        val sink = PcmOutputSink(
            outputs, effects, AudioOutputProbe(), PcmOutputRoute(ContextWrapper(null), effects) { }, { null }, wired,
        ).apply {
            setListener(object : AudioSink.Listener {
                override fun onPositionDiscontinuity() { jumps++ }
                override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = Unit
                override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) = Unit
                override fun onAudioSinkError(audioSinkError: Exception) { sinkError = audioSinkError }
            })
            setClock(object : Clock by Clock.DEFAULT { override fun elapsedRealtime() = nowMs })
            configure(config)
        }

        fun write(input: ByteBuffer, timeUs: Long) {
            repeat(2_000) {
                if (sink.handleBuffer(input, timeUs, 1)) {
                    assertFalse(input.hasRemaining())
                    return
                }
            }
            error("PCM write stalled")
        }

        fun finish() {
            repeat(2_000) {
                sink.playToEndOfStream()
                if (sink.isEnded) return
            }
            error("PCM drain stalled")
        }

        override fun close() = sink.release()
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

    @Test fun highRate192kVariableSpeedWithEffectsAnd24BitShortWritesProducesCleanAudio() {
        val rate = 192_000
        val channels = 2
        val frames = rate // 1 second
        val input = data(frames * channels * Float.SIZE_BYTES)
        repeat(frames) { i ->
            val s = (0.35 * sin(2.0 * PI * 440.0 * i / rate)).toFloat()
            input.putFloat(s).putFloat(-s)
        }
        input.flip()
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .setSampleRate(rate)
            .setChannelCount(channels)
            .build()
        val preset = AudioEffects.hall.copy(equalizer = AudioEffects.preset("bass").equalizer)
        val effects = PcmEffectsAudioProcessor(preset)
        val pipeline = PcmPipeline(
            format, null, C.ENCODING_PCM_24BIT, true,
            true, PlaybackParameters(1.2f), PlaybackAudioProcessorChain(effects), rate,
        )
        val results = ByteArrayOutputStream()
        fun write(bytes: ByteBuffer): Boolean {
            val take = minOf(6_000, bytes.remaining())
            val aligned = (take / 6) * 6
            if (aligned == 0) return false
            val part = ByteArray(aligned)
            bytes.get(part)
            results.write(part)
            return !bytes.hasRemaining()
        }
        val startNs = System.nanoTime()
        val limit = input.limit()
        val chunkBytes = 2_048 * channels * Float.SIZE_BYTES
        var spins = 0
        while (input.position() < limit) {
            input.limit(minOf(limit, input.position() + chunkBytes))
            while (!pipeline.write(input, ::write)) check(++spins < 200_000)
        }
        while (!pipeline.drain(true, ::write)) check(++spins < 200_000)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        pipeline.reset()

        val out = results.toByteArray()
        assertTrue("output must be non-empty", out.isNotEmpty())
        assertEquals("output must stay 6-byte stereo 24-bit frame aligned", 0, out.size % 6)
        val outFrames = out.size / 6
        val expectedFrames = rate / 1.2
        assertEquals("duration=$outFrames", expectedFrames, outFrames.toDouble(), 2_000.0)
        var energy = 0.0
        var maxSample = 0.0
        var bi = 0
        val totalSamples = outFrames * channels
        repeat(totalSamples) {
            val v = (out[bi].toInt() and 0xFF) or
                ((out[bi + 1].toInt() and 0xFF) shl 8) or
                (out[bi + 2].toInt() shl 16)
            val s = v / 8_388_608.0
            assertTrue("sample out of range: $s", s.isFinite() && abs(s) <= 1.0)
            energy += s * s
            maxSample = maxOf(maxSample, abs(s))
            bi += 3
        }
        val rms = kotlin.math.sqrt(energy / totalSamples)
        assertTrue("rms too low: $rms", rms > 0.05)
        assertTrue("peak too high: $maxSample", maxSample <= 0.995)
        assertTrue("processing 1s of 192kHz stereo took ${elapsedMs}ms (must be <1000ms)", elapsedMs < 1_000L)
    }

    @Test fun highRate384kVariableSpeedWithEffectsAnd24BitShortWritesProducesCleanAudio() {
        val rate = 384_000
        val channels = 2
        val frames = rate // 1 second
        val input = data(frames * channels * Float.SIZE_BYTES)
        repeat(frames) { i ->
            val s = (0.35 * sin(2.0 * PI * 440.0 * i / rate)).toFloat()
            input.putFloat(s).putFloat(-s)
        }
        input.flip()
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .setSampleRate(rate)
            .setChannelCount(channels)
            .build()
        val preset = AudioEffects.hall.copy(equalizer = AudioEffects.preset("bass").equalizer)
        val effects = PcmEffectsAudioProcessor(preset)
        val pipeline = PcmPipeline(
            format, null, C.ENCODING_PCM_24BIT, true,
            true, PlaybackParameters(1.5f), PlaybackAudioProcessorChain(effects), rate,
        )
        val results = ByteArrayOutputStream()
        fun write(bytes: ByteBuffer): Boolean {
            val take = minOf(12_000, bytes.remaining())
            val aligned = (take / 6) * 6
            if (aligned == 0) return false
            val part = ByteArray(aligned)
            bytes.get(part)
            results.write(part)
            return !bytes.hasRemaining()
        }
        val startNs = System.nanoTime()
        val limit = input.limit()
        val chunkBytes = 4_096 * channels * Float.SIZE_BYTES
        var spins = 0
        while (input.position() < limit) {
            input.limit(minOf(limit, input.position() + chunkBytes))
            while (!pipeline.write(input, ::write)) check(++spins < 200_000)
        }
        while (!pipeline.drain(true, ::write)) check(++spins < 200_000)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        pipeline.reset()

        val out = results.toByteArray()
        assertTrue("output must be non-empty", out.isNotEmpty())
        assertEquals("output must stay 6-byte stereo 24-bit frame aligned", 0, out.size % 6)
        val outFrames = out.size / 6
        val expectedFrames = rate / 1.5
        assertEquals("duration=$outFrames", expectedFrames, outFrames.toDouble(), 4_000.0)
        var energy = 0.0
        var maxSample = 0.0
        var bi = 0
        val totalSamples = outFrames * channels
        repeat(totalSamples) {
            val v = (out[bi].toInt() and 0xFF) or
                ((out[bi + 1].toInt() and 0xFF) shl 8) or
                (out[bi + 2].toInt() shl 16)
            val s = v / 8_388_608.0
            assertTrue("sample out of range: $s", s.isFinite() && abs(s) <= 1.0)
            energy += s * s
            maxSample = maxOf(maxSample, abs(s))
            bi += 3
        }
        val rms = kotlin.math.sqrt(energy / totalSamples)
        assertTrue("rms too low: $rms", rms > 0.05)
        assertTrue("peak too high: $maxSample", maxSample <= 0.995)
        assertTrue("processing 1s of 384kHz stereo took ${elapsedMs}ms (must be <500ms)", elapsedMs < 500L)
    }

    @Test fun monoToStereoAndNonIntegerResamplingProduceCleanAlignedAudio() {
        val cases = listOf(
            Triple(22_050, 44_100, 1 to 2),
            Triple(24_000, 48_000, 1 to 2),
            Triple(44_100, 48_000, 2 to 2),
            Triple(96_000, 44_100, 2 to 2),
        )
        for ((inRate, outRate, chPair) in cases) {
            val (inCh, outCh) = chPair
            val inFrames = inRate / 2 // 0.5 s
            val input = data(inFrames * inCh * Float.SIZE_BYTES)
            repeat(inFrames) { i ->
                val s = (0.5 * sin(2.0 * PI * 440.0 * i / inRate)).toFloat()
                if (inCh == 1) input.putFloat(s) else input.putFloat(s).putFloat(s)
            }
            input.flip()
            val format = Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_FLOAT)
                .setSampleRate(inRate)
                .setChannelCount(inCh)
                .build()
            val mapping = if (inCh == 1 && outCh == 2) ImmutableIntArray.of(0, 0) else null
            val pipeline = PcmPipeline(
                format, mapping, C.ENCODING_PCM_FLOAT, true,
                false, PlaybackParameters.DEFAULT, PlaybackAudioProcessorChain(PcmEffectsAudioProcessor()), outRate,
            )
            val results = ByteArrayOutputStream()
            fun write(bytes: ByteBuffer): Boolean {
                val take = minOf(1024, bytes.remaining())
                val aligned = (take / (outCh * 4)) * (outCh * 4)
                if (aligned == 0) return false
                val part = ByteArray(aligned)
                bytes.get(part)
                results.write(part)
                return !bytes.hasRemaining()
            }
            val limit = input.limit()
            val chunkBytes = 333 * inCh * Float.SIZE_BYTES
            var spins = 0
            while (input.position() < limit) {
                input.limit(minOf(limit, input.position() + chunkBytes))
                while (!pipeline.write(input, ::write)) check(++spins < 200_000)
            }
            while (!pipeline.drain(true, ::write)) check(++spins < 200_000)
            assertTrue(pipeline.drain(true, ::write))
            pipeline.reset()

            val out = ByteBuffer.wrap(results.toByteArray()).order(ByteOrder.nativeOrder())
            assertEquals("$inRate->$outRate alignment", 0, out.remaining() % (outCh * 4))
            val outFrames = out.remaining() / (outCh * 4)
            val expectedFrames = (inFrames.toDouble() * outRate / inRate)
            assertEquals("$inRate->$outRate frameCount", expectedFrames, outFrames.toDouble(), maxOf(2.0, expectedFrames * 0.005))
            var energy = 0.0
            for (i in 0 until outFrames) {
                val l = out.getFloat(i * outCh * 4)
                val r = if (outCh == 2) out.getFloat(i * outCh * 4 + 4) else l
                assertTrue("$inRate->$outRate finite", l.isFinite() && r.isFinite())
                assertTrue("$inRate->$outRate bounds", abs(l) <= 1f && abs(r) <= 1f)
                if (inCh == 1 && outCh == 2) assertEquals("$inRate->$outRate mono copy", l, r, 0f)
                if (i in (outFrames / 10) until (outFrames * 9 / 10)) energy += l * l
            }
            val measured = outFrames * 8 / 10
            val rms = kotlin.math.sqrt(energy / measured)
            assertEquals("$inRate->$outRate sine rms", 0.5 / kotlin.math.sqrt(2.0), rms, 0.02)
        }
    }
}
