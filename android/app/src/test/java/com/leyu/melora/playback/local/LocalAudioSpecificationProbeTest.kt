package com.leyu.melora.playback.local

import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.AUDIO_PROBE_MAX_ID3_BYTES
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAudioSpecificationProbeTest {
    @Test
    fun legacyMissingFieldsAreFilledFromRealStreamInfoWithoutAndroidMetadataApis() {
        for (depth in listOf(16, 24, 32)) {
            val metadata = requireNotNull(readLocalFlacMetadata(ByteArrayInputStream(flacHeader(depth)).buffered()))
            val oldApiMetadata = AudioSpecification("audio/flac", 0, 640_000, -1)
            val spec = mergeLocalAudioSpecification(metadata.spec, oldApiMetadata)

            assertEquals("audio/flac", spec.mimeType)
            assertEquals(48_000, spec.sampleRate)
            assertEquals(depth, spec.bitDepth)
            assertEquals(2, spec.channelCount)
            assertEquals(640_000, spec.bitrate)
            assertEquals(1_000L, metadata.durationMs)
            assertEquals(if (depth == 16) "SQ" else "HR", spec.qualityBadge?.compactLabel)
        }
    }

    @Test
    fun id3PrefixAndFooterAreSkippedEvenWithShortReads() {
        val body = ByteArray(8_180)
        val payload = id3Header(body.size, footer = true) + body + ByteArray(10) + flacHeader(24)
        val source = object : ByteArrayInputStream(payload) {
            override fun read(target: ByteArray, offset: Int, length: Int): Int =
                super.read(target, offset, minOf(length, 7))
        }

        val metadata = requireNotNull(readLocalFlacMetadata(source.buffered()))

        assertEquals(24, metadata.spec.bitDepth)
        assertEquals(48_000, metadata.spec.sampleRate)
    }

    @Test
    fun headerProbeDoesNotConsumeAudioBody() {
        val payload = flacHeader(24) + ByteArray(256 * 1024)
        val source = ByteArrayInputStream(payload)

        assertNotNull(readLocalFlacMetadata(source.buffered()))

        // BufferedInputStream 可预取一个缓冲块，但不能遍历或缓存整曲。
        assertTrue(source.available() >= payload.size - 8_192)
    }

    @Test
    fun oversizedOrRepeatedId3PrefixesStopBeforeAnUnboundedSkip() {
        val source = object : ByteArrayInputStream(id3Header(AUDIO_PROBE_MAX_ID3_BYTES) + flacHeader(24)) {
            override fun skip(count: Long): Long = error("oversized tag must not be traversed")
        }
        assertNull(readLocalFlacMetadata(source.buffered()))
        val manyTags = (1..9).fold(byteArrayOf()) { bytes, _ -> bytes + id3Header(0) } + flacHeader(24)
        assertNull(readLocalFlacMetadata(ByteArrayInputStream(manyTags).buffered()))
    }

    @Test
    fun malformedOrTruncatedHeadersDoNotFabricateLosslessDepth() {
        assertNull(readLocalFlacMetadata(ByteArrayInputStream(flacHeader(24).copyOf(30)).buffered()))
        assertNull(readLocalFlacMetadata(ByteArrayInputStream(ByteArray(100)).buffered()))
        val wrongBlock = flacHeader(24).apply { this[4] = 4 }
        assertNull(readLocalFlacMetadata(ByteArrayInputStream(wrongBlock).buffered()))
        val invalidSampleRate = flacHeader(24).apply { ByteBuffer.wrap(this).putLong(18, 0L) }
        assertNull(readLocalFlacMetadata(ByteArrayInputStream(invalidSampleRate).buffered()))

        val unknown = AudioSpecification("audio/alac", 48_000, -1, -1)
        val merged = mergeLocalAudioSpecification(unknown, unknown.copy(bitrate = 400_000))
        assertEquals(-1, merged.bitDepth)
        assertNull(merged.qualityBadge)
    }

    @Test
    fun compatibleKnownFieldsSurvivePartialProbes() {
        val known = AudioSpecification("audio/x-flac", 48_000, 640_000, 24, 2)
        val measured = AudioSpecification("audio/flac", 48_000, -1, 24, -1)
        assertEquals(known.copy(mimeType = "audio/flac"), mergeLocalAudioSpecification(measured, known))

        // MMR 常报告容器 MIME，单音轨 extractor 的编码与既有码率应合并。
        val container = AudioSpecification("audio/mp4", 0, 256_000, -1)
        val aac = AudioSpecification("audio/mp4a-latm", 44_100, -1, -1, 2)
        val actual = mergeLocalAudioSpecification(aac, container)
        assertEquals(256_000, actual.bitrate)
        assertEquals("AAC", actual.codecLabel)
        assertNotNull(actual.qualityBadge)
    }

    @Test
    fun conflictingKnownFieldsAreNotAttachedToMeasuredTrack() {
        val measured = AudioSpecification("audio/flac", 48_000, -1, 24, 2)
        assertEquals(measured, mergeLocalAudioSpecification(measured,
            AudioSpecification("audio/flac", 96_000, 640_000, 16, 2)))
        assertEquals(measured, mergeLocalAudioSpecification(measured,
            AudioSpecification("audio/mpeg", 48_000, 320_000, -1, 2)))
    }

    @Test
    fun probeEligibilityDependsOnFormatAndLegacyApiCapabilities() {
        assertTrue(needsLocalAudioSpecification(null))
        assertTrue(needsLocalAudioSpecification(AudioSpecification("audio/mp4", 44_100, 256_000)))
        assertTrue(needsLocalAudioSpecification(AudioSpecification("audio/flac", 48_000, 640_000), false))
        assertFalse(needsLocalAudioSpecification(AudioSpecification("audio/flac", 48_000, -1, 24), false))
        assertTrue(needsLocalAudioSpecification(AudioSpecification("audio/mpeg", 0, 320_000)))
        assertFalse(needsLocalAudioSpecification(AudioSpecification("audio/mpeg", 0, 320_000), false))
        assertTrue(needsLocalAudioSpecification(AudioSpecification("audio/mpeg", 44_100, 0), false))
        assertTrue(needsLocalAudioSpecification(AudioSpecification("audio/mpeg", 44_100, 500), false))
        assertFalse(needsLocalAudioSpecification(AudioSpecification("audio/opus", 48_000, -1)))
        assertFalse(needsLocalAudioSpecification(AudioSpecification("audio/eac3-joc", 48_000, -1)))
        assertFalse(needsLocalAudioSpecification(AudioSpecification("audio/dsd", 2_822_400, -1)))
    }

    private fun flacHeader(depth: Int): ByteArray = ByteArray(42).apply {
        byteArrayOf(102, 76, 97, 67, 0x80.toByte(), 0, 0, 34).copyInto(this)
        ByteBuffer.wrap(this).putLong(18,
            (48_000L shl 44) or (1L shl 41) or ((depth - 1L) shl 36) or 48_000L)
    }

    private fun id3Header(bodySize: Int, footer: Boolean = false): ByteArray = byteArrayOf(
        73, 68, 51, 4, 0, if (footer) 0x10 else 0,
        ((bodySize ushr 21) and 0x7f).toByte(), ((bodySize ushr 14) and 0x7f).toByte(),
        ((bodySize ushr 7) and 0x7f).toByte(), (bodySize and 0x7f).toByte(),
    )
}
