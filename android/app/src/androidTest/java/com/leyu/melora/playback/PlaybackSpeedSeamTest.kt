package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.DefaultAudioSink.DefaultAudioProcessorChain
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.collect.ImmutableList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackSpeedSeamTest {
    @Test
    fun speedChangeSmoothsRealSonicDrainAndFirstOutputWithoutMovingSamples() {
        for (target in listOf(1f, 1.5f)) {
            for (channels in 1..2) {
                var originalPeak = 0.0
                var smoothedPeak = 0.0
                for (phase in 0 until 12) {
                    val cut = 12_007 + 17 * phase
                    val pcm = sine(cut + 12_003, channels, phase)
                    val raw = renderSections(referenceChain(), pcm, channels, cut, target)
                    // 仍由 Media3 独立校验时长和脉冲，反相稳态样本与独立起播的两段对照。
                    val steady = if (channels == 1) raw else Sections(
                        stereoSegment(pcm.copyOf(cut * channels), 1.25f),
                        stereoSegment(pcm.copyOfRange(cut * channels, pcm.size), target),
                    )
                    val fixed = renderSections(PlaybackAudioProcessorChain(PcmEffectsAudioProcessor()), pcm, channels, cut, target)
                    assertEquals(raw.before.size, fixed.before.size)
                    assertEquals(raw.after.size, fixed.after.size)
                    val stableOffset = CHANNEL_WINDOW_FRAMES * channels
                    assertArrayEquals(steady.before.copyOf(steady.before.size - stableOffset),
                        fixed.before.copyOf(fixed.before.size - stableOffset))
                    assertArrayEquals(steady.after.copyOfRange(stableOffset, steady.after.size),
                        fixed.after.copyOfRange(stableOffset, fixed.after.size))

                    val steadyP99 = steadyDifferenceP99(raw.before, channels)
                    originalPeak = maxOf(originalPeak, boundaryDifference(raw, channels).toDouble() / steadyP99)
                    smoothedPeak = maxOf(smoothedPeak, boundaryDifference(fixed, channels).toDouble() / steadyP99)
                    if (channels == 2) {
                        // 两声道互为反相，能检出跨声道取样或声道顺序错误。
                        for (segment in listOf(fixed.before, fixed.after)) {
                            assertTrue(segment.indices.step(2).all { abs(segment[it].toInt() + segment[it + 1]) <= 1 })
                        }
                    }
                }
                android.util.Log.i("SpeedSeam", "1.25→$target channels=$channels original=$originalPeak fixed=$smoothedPeak")
                assertTrue("真实 Sonic 旧段应复现采样脉冲，ratio=$originalPeak", originalPeak >= 12.0)
                assertTrue("两侧衔接的最大差分应接近稳态，speed=$target channels=$channels ratio=$smoothedPeak",
                    smoothedPeak <= 5.0)
            }
        }
    }

    @Test
    fun revertingSpeedWhileSonicIsDrainingStillSmoothsBothSides() {
        val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor())
        val pcm = Pipeline(chain, channels = 1, speed = 1.25f)
        val cut = 12_058
        val samples = sine(cut + 12_003, 1, 3)
        val beforeDrain = pcm.write(samples.copyOf(cut))
        chain.onSpeedChangeRequested(PlaybackParameters(1.5f))
        val sonic = chain.audioProcessors.last()
        sonic.queueEndOfStream()
        chain.onSpeedChangeRequested(PlaybackParameters(1.25f))
        val buffer = sonic.output.asShortBuffer()
        val tail = ShortArray(buffer.remaining()).also { buffer.get(it) }
        pcm.applySpeed(1.25f, positionUs = cut * 1_000_000L / SAMPLE_RATE)
        val after = pcm.write(samples.copyOfRange(cut, samples.size)) + pcm.drain()
        val fixed = Sections(beforeDrain + tail, after)
        val raw = renderSections(referenceChain(), samples, 1, cut, target = 1.25f)
        assertEquals(raw.before.size, fixed.before.size)
        assertEquals(raw.after.size, fixed.after.size)
        assertEquals(0, after.first().toInt())
        assertTrue(boundaryDifference(fixed, 1) < boundaryDifference(raw, 1) / 4)
    }

    @Test
    fun returningToNormalSpeedWithEffectsOffFadesOnlyTheFirstFourMilliseconds() {
        val cut = 12_058
        val samples = sine(cut + 12_003, 1, 3)
        val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor())
        val sections = renderSections(chain, samples, 1, cut, target = 1f)
        assertTrue(chain.audioProcessors.first().isActive)
        assertTrue(abs(samples[cut].toInt()) > 10_000)
        assertEquals(0, sections.after.first().toInt())
        val fadeFrames = SAMPLE_RATE / 250
        assertArrayEquals(samples.copyOfRange(cut + fadeFrames, samples.size),
            sections.after.copyOfRange(fadeFrames, sections.after.size))
    }

    @Test
    fun repeatedPlaybackParametersLeaveBothPcmSegmentsUnchanged() {
        val cut = 12_019
        val pcm = sine(cut + 12_003, 1, 7)
        val raw = renderSections(referenceChain(), pcm, 1, cut, target = 1.25f)
        val fixed = renderSections(PlaybackAudioProcessorChain(PcmEffectsAudioProcessor()), pcm, 1, cut, target = 1.25f)
        assertArrayEquals(raw.before, fixed.before)
        assertArrayEquals(raw.after, fixed.after)
    }

    @Test
    fun enteringSonicWithConcertPreservesReverbAndFilterHistory() {
        val preset = AudioEffects.preset("concert")
        val cut = 40_007
        val samples = sine(cut + 12_003, 1, 3)
        // 参考波形先用同一份连续音效处理整段，再单独做 1× → 1.25× 时间拉伸。
        val continuous = Pipeline(DefaultAudioProcessorChain(PcmEffectsAudioProcessor(preset)), 1, 1f)
        val effected = continuous.write(samples) + continuous.drain()
        val expected = renderSections(referenceChain(), effected, 1, cut, target = 1.25f, initialSpeed = 1f)
        val fixed = renderSections(PlaybackAudioProcessorChain(PcmEffectsAudioProcessor(preset)), samples,
            1, cut, target = 1.25f, initialSpeed = 1f)
        assertArrayEquals(expected.before, fixed.before)
        assertArrayEquals(expected.after, fixed.after)
    }

    @Test
    fun enteringSonicFromOneTimesKeepsEvenAnIntentionalTransient() {
        val channels = 2
        val cut = 12_007
        val pcm = sine(cut + 12_003, channels, 3).apply {
            this[cut * channels] = 28_000
            this[cut * channels + 1] = -22_000
        }
        val start = cut * channels
        val raw = renderSections(referenceChain(), pcm, channels, cut, target = 1.25f, initialSpeed = 1f)
        val fixed = renderSections(PlaybackAudioProcessorChain(PcmEffectsAudioProcessor()), pcm, channels, cut,
            target = 1.25f, initialSpeed = 1f)
        assertEquals(raw.after.size, fixed.after.size)
        assertArrayEquals(pcm.copyOf(start), fixed.before)
        assertArrayEquals(pcm.copyOfRange(start, start + channels), fixed.after.copyOf(channels))
        assertArrayEquals(stereoSegment(pcm.copyOfRange(start, pcm.size), 1.25f), fixed.after)
    }

    // 反相声道混合后相消，Rust 会改用左声道找周期并调整重叠位置。
    private fun stereoSegment(samples: ShortArray, speed: Float): ShortArray {
        if (speed == 1f) return samples
        val pcm = Pipeline(PlaybackAudioProcessorChain(PcmEffectsAudioProcessor()), 2, speed)
        return (pcm.write(samples) + pcm.drain()).also { pcm.reset() }
    }

    @Test
    fun outgoingSonicTailIsSmoothedAtSlowAndFastSpeeds() {
        for ((oldSpeed, newSpeed) in listOf(0.5f to 0.75f, 0.75f to 1f, 2.75f to 3f, 3f to 2.75f)) {
            var rawPeak = 0
            var fixedPeak = 0
            for (phase in listOf(0, 3, 7, 10)) {
                val cut = 12_007 + 17 * phase
                val pcm = sine(cut + 12_003, 1, phase)
                val raw = renderSections(referenceChain(), pcm, 1, cut, target = newSpeed, initialSpeed = oldSpeed)
                val fixed = renderSections(PlaybackAudioProcessorChain(PcmEffectsAudioProcessor()), pcm, 1, cut,
                    target = newSpeed, initialSpeed = oldSpeed)
                assertEquals(raw.before.size, fixed.before.size)
                assertEquals(raw.after.size, fixed.after.size)
                // 0.5×的尾部脉冲可能出现在结束前二十多毫秒。
                rawPeak = maxOf(rawPeak, boundaryDifference(raw, 1, windowMs = 25))
                fixedPeak = maxOf(fixedPeak, boundaryDifference(fixed, 1, windowMs = 25))
            }
            assertTrue("$oldSpeed→$newSpeed 的尾部脉冲应减小，原始=$rawPeak 平滑后=$fixedPeak",
                fixedPeak < rawPeak / 2)
        }
    }

    @Test
    fun seekAndResetDoNotBlendPreviouslyPlayedSamplesIntoNewStream() {
        for (reset in listOf(false, true)) {
            val chain = PlaybackAudioProcessorChain(PcmEffectsAudioProcessor(AudioEffects.preset("concert")))
            val pcm = Pipeline(chain, channels = 2, speed = 1.25f)
            val loud = sine(12_011, 2, 3)
            assertTrue(pcm.write(loud).any { it.toInt() != 0 })
            chain.onSpeedChangeRequested(PlaybackParameters(1f))
            chain.onDiscontinuity()
            if (reset) pcm.reset()
            pcm.applySpeed(1f, positionUs = 3_000_000L)
            val silence = ShortArray(4_096 * 2)
            assertArrayEquals(silence, pcm.write(silence) + pcm.drain())
        }
    }

    private data class Sections(val before: ShortArray, val after: ShortArray)

    private fun renderSections(
        chain: AudioProcessorChain,
        source: ShortArray,
        channels: Int,
        cutFrame: Int,
        target: Float,
        initialSpeed: Float = 1.25f,
    ): Sections {
        val pcm = Pipeline(chain, channels, speed = initialSpeed)
        val cut = cutFrame * channels
        val oldOutput = pcm.write(source.copyOf(cut))
        (chain as? PlaybackAudioProcessorChain)?.onSpeedChangeRequested(PlaybackParameters(target))
        val before = oldOutput + pcm.drain()
        pcm.applySpeed(target, positionUs = cutFrame * 1_000_000L / SAMPLE_RATE)
        return Sections(before, pcm.write(source.copyOfRange(cut, source.size)) + pcm.drain())
    }

    private class Pipeline(private val chain: AudioProcessorChain, channels: Int, speed: Float) {
        private val format = AudioProcessor.AudioFormat(SAMPLE_RATE, channels, C.ENCODING_PCM_16BIT)
        private val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(chain.audioProcessors))

        init {
            chain.applyPlaybackParameters(PlaybackParameters(speed))
            pipeline.configure(format)
            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        }

        fun applySpeed(speed: Float, positionUs: Long) {
            chain.applyPlaybackParameters(PlaybackParameters(speed))
            pipeline.flush(AudioProcessor.StreamMetadata.Builder().setPositionOffsetUs(positionUs).build())
        }

        fun reset() {
            pipeline.reset()
            pipeline.configure(format)
        }

        fun write(input: ShortArray): ShortArray {
            val result = ArrayList<Short>()
            val samplesPerChunk = 1_024 * format.channelCount
            for (start in input.indices step samplesPerChunk) {
                val end = minOf(input.size, start + samplesPerChunk)
                val bytes = ByteBuffer.allocateDirect((end - start) * Short.SIZE_BYTES).order(ByteOrder.nativeOrder())
                for (index in start until end) bytes.putShort(input[index])
                bytes.flip()
                while (bytes.hasRemaining()) {
                    val before = bytes.position()
                    pipeline.queueInput(bytes)
                    val read = readAvailable(result)
                    check(read || before != bytes.position()) { "PCM processor did not consume input" }
                }
            }
            return result.toShortArray()
        }

        fun drain(): ShortArray {
            val result = ArrayList<Short>()
            pipeline.queueEndOfStream()
            while (!pipeline.isEnded) check(readAvailable(result) || pipeline.isEnded)
            return result.toShortArray()
        }

        private fun readAvailable(result: MutableList<Short>): Boolean {
            var read = false
            while (true) {
                val bytes = pipeline.output.order(ByteOrder.nativeOrder())
                if (!bytes.hasRemaining()) return read
                while (bytes.hasRemaining()) result += bytes.short
                read = true
            }
        }
    }

    private fun referenceChain() = DefaultAudioProcessorChain(PcmEffectsAudioProcessor())

    private fun sine(frames: Int, channels: Int, phase: Int) = ShortArray(frames * channels) { index ->
        val value = (24_000 * sin(2 * PI * (100.0 * (index / channels) / SAMPLE_RATE + phase / 12.0))).roundToInt()
        (if (index % channels == 0) value else -value).toShort()
    }

    private fun steadyDifferenceP99(samples: ShortArray, channels: Int): Int {
        val differences = (1_000 until samples.size / channels - 1_000).map { frame ->
            val i = frame * channels
            abs(samples[i].toInt() - samples[i - channels])
        }.sorted()
        return differences[(differences.lastIndex * 0.99).toInt()].coerceAtLeast(1)
    }

    private fun boundaryDifference(sections: Sections, channels: Int, windowMs: Int = 6): Int {
        val sampleCount = SAMPLE_RATE * windowMs / 1_000 * channels
        val boundary = sections.before.takeLast(sampleCount) + sections.after.take(sampleCount)
        return (channels until boundary.size).maxOf { i -> abs(boundary[i].toInt() - boundary[i - channels]) }
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNEL_WINDOW_FRAMES = SAMPLE_RATE * 50 / 1_000
    }
}
