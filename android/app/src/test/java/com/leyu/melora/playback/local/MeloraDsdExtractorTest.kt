package com.leyu.melora.playback.local

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class MeloraDsdExtractorTest {
    @Test fun xingPeekOnlyMasksKnownEncoderNamesAndPreservesTrim() {
        fun frame(encoder: String, flags: Int, tagOffset: Int): ByteArray {
            val frame = ByteBuffer.allocate(417)
            frame.putInt(0xFFFB9000.toInt()) // MPEG-1 Layer III，44.1 kHz 立体声。
            frame.position(36)
            frame.put("Xing".toByteArray()).putInt(flags)
            frame.position(tagOffset)
            frame.put(encoder.toByteArray())
            frame.putInt(tagOffset + 20, (576 shl 12) or 128)
            return frame.array()
        }
        for ((flags, offset) in listOf(15 to 156, 3 to 52, 0 to 44)) {
            for (encoder in listOf("Lavc", "LAME", "Lavf", "test")) {
                val input = frame(encoder, flags, offset)
                val expected = input.copyOf()
                if (encoder != "test") expected[offset] = 0
                input.useRawXingTrim()
                assertArrayEquals(expected, input)
            }
        }
        val tag = frame("LAME", 15, 156)
        for (other in listOf(tag.copyOf(179), tag.apply { this[36] = 0 })) {
            val original = other.copyOf()
            other.useRawXingTrim()
            assertArrayEquals(original, other)
        }
    }

    @Test fun acceptsOnlyStandardDsdByteRatesFromBothFamilies() {
        for (base in listOf(44_100, 48_000)) {
            for (multiple in 0..256) {
                val rate = base * multiple
                assertEquals(multiple in listOf(8, 16, 32, 64, 128), isValidDsdByteRate(rate))
                assertFalse(isValidDsdByteRate(rate + 1))
            }
        }
        assertFalse(isValidDsdByteRate(-352_800))
    }

    private class MemoryExtractorInput(private val data: ByteArray) : ExtractorInput {
        private var readPos = 0
        private var peekPos = 0

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (readPos >= data.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, data.size - readPos)
            data.copyInto(buffer, offset, readPos, readPos + n)
            readPos += n
            peekPos = readPos
            return n
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (readPos >= data.size) {
                if (allowEndOfInput) return false
                throw java.io.EOFException()
            }
            val n = minOf(length, data.size - readPos)
            if (n < length && !allowEndOfInput) throw java.io.EOFException()
            data.copyInto(target, offset, readPos, readPos + n)
            readPos += n
            peekPos = readPos
            return n == length
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int) {
            readFully(target, offset, length, false)
        }

        override fun skip(length: Int): Int {
            val n = minOf(length, data.size - readPos)
            readPos += n
            peekPos = readPos
            return if (n == 0 && data.size > 0) C.RESULT_END_OF_INPUT else n
        }

        override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean = skip(length) == length
        override fun skipFully(length: Int) { skipFully(length, false) }

        override fun peek(target: ByteArray, offset: Int, length: Int): Int {
            if (peekPos >= data.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, data.size - peekPos)
            data.copyInto(target, offset, peekPos, peekPos + n)
            peekPos += n
            return n
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (peekPos + length > data.size) {
                if (allowEndOfInput) return false
                throw java.io.EOFException()
            }
            data.copyInto(target, offset, peekPos, peekPos + length)
            peekPos += length
            return true
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int) {
            peekFully(target, offset, length, false)
        }

        override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean {
            if (peekPos + length > data.size) return false
            peekPos += length
            return true
        }

        override fun advancePeekPosition(length: Int) { advancePeekPosition(length, false) }
        override fun resetPeekPosition() { peekPos = readPos }
        override fun getPeekPosition(): Long = peekPos.toLong()
        override fun getPosition(): Long = readPos.toLong()
        override fun getLength(): Long = data.size.toLong()
        override fun <E : Throwable> setRetryPosition(attemptPosition: Long, e: E) = throw e

        fun seekTo(pos: Int) {
            readPos = pos
            peekPos = pos
        }
    }

    private class CapturingOutput : ExtractorOutput, TrackOutput {
        var format: Format? = null
        var seekMap: SeekMap? = null
        var ended = false
        val samples = ByteArrayOutputStream()
        val timestamps = mutableListOf<Long>()

        override fun track(id: Int, type: Int): TrackOutput = this
        override fun endTracks() { ended = true }
        override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }

        override fun format(format: Format) { this.format = format }
        override fun sampleData(
            input: androidx.media3.common.DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int = throw UnsupportedOperationException()

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            samples.write(data.data, data.position, length)
            data.skipBytes(length)
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            timestamps += timeUs
        }
    }

    @Test fun sniffAcceptsMdsdAndRejectsWavAndShortInputs() {
        val extractor = MeloraDsdExtractor()
        assertTrue(extractor.sniff(MemoryExtractorInput(dsdHeader(352_800, 2, 1024L, 4))))
        assertFalse(extractor.sniff(MemoryExtractorInput(pcmHeader(44_100, 2, 2, 1024L))))
        assertFalse(extractor.sniff(MemoryExtractorInput(byteArrayOf('M'.code.toByte(), 'D'.code.toByte()))))
    }

    @Test fun truncatedHeaderOrStereoPayloadNeverReportsACleanEnd() {
        val stream = dsdHeader(352_800, 2, 8_193, 4) + ByteArray(16_386)
        for (length in listOf(0, 31, 32, stream.size - 2, stream.size - 1)) {
            val input = MemoryExtractorInput(stream.copyOf(length))
            val extractor = MeloraDsdExtractor().apply { init(CapturingOutput()) }
            assertThrows(java.io.EOFException::class.java) {
                val position = PositionHolder()
                while (extractor.read(input, position) == Extractor.RESULT_CONTINUE) {
                    // 等待被截断的末帧。
                }
            }
        }
    }

    @Test fun extractsRawDsdFramesAndSeeksToExactByteFrameBoundary() {
        val totalFrames = 20_000L
        val payload = ByteArray(totalFrames.toInt() * 2) { i -> ((i * 13 + 7) and 0xFF).toByte() }
        val stream = dsdHeader(352_800, 2, totalFrames, 4) + payload
        val input = MemoryExtractorInput(stream)
        val out = CapturingOutput()
        val extractor = MeloraDsdExtractor()
        extractor.init(out)
        val pos = PositionHolder()
        while (extractor.read(input, pos) == Extractor.RESULT_CONTINUE) {
            // drain
        }

        assertTrue(out.ended)
        val fmt = out.format
        assertNotNull(fmt)
        assertEquals(MELORA_DSD_MIME_TYPE, fmt!!.sampleMimeType)
        assertEquals(352_800, fmt.sampleRate)
        assertEquals(2, fmt.channelCount)
        assertEquals(352_800 * 16, fmt.averageBitrate)
        assertArrayEquals(payload, out.samples.toByteArray())
        assertEquals(0L, out.timestamps.first())

        val map = out.seekMap
        assertNotNull(map)
        assertTrue(map!!.isSeekable)
        val halfUs = map.durationUs / 2
        val pt = map.getSeekPoints(halfUs).first
        assertEquals(0L, (pt.position - MELORA_DSD_HEADER_SIZE) % 2L)

        // Mid-stream seek reads exact tail bytes from seek point.
        out.samples.reset()
        extractor.seek(pt.position, pt.timeUs)
        input.seekTo(pt.position.toInt())
        while (extractor.read(input, pos) == Extractor.RESULT_CONTINUE) {
            // drain
        }
        val expectedOffset = (pt.position - MELORA_DSD_HEADER_SIZE).toInt()
        assertArrayEquals(payload.copyOfRange(expectedOffset, payload.size), out.samples.toByteArray())
    }
}
