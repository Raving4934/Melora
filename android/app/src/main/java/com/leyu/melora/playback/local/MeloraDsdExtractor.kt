package com.leyu.melora.playback.local

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun isValidDsdByteRate(byteRate: Int): Boolean {
    if (byteRate <= 0) return false
    for (base in intArrayOf(44_100, 48_000)) {
        var mult = 8
        while (mult <= 128) {
            if (byteRate == base * mult) return true
            mult *= 2
        }
    }
    return false
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun meloraExtractorsFactory(): ExtractorsFactory {
    val defaults = DefaultExtractorsFactory()
    return ExtractorsFactory {
        val base = defaults.createExtractors()
        Array(base.size + 1) { index ->
            if (index == 0) MeloraDsdExtractor() else base[index - 1]
        }
    }
}

/** 解封装内部 MDSD 原始 DSD 流，绝不将 DSD 码流伪装成 PCM WAV 交给平台混音器。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class MeloraDsdExtractor : Extractor {
    private var output: ExtractorOutput? = null
    private var trackOutput: TrackOutput? = null
    private var headerParsed = false
    private var dsdByteRate = 0
    private var channels = 0
    private var totalFrames = 0L
    private var payloadBytes = 0L
    private var positionBytes = 0L
    private val readBuffer = ByteArray(CHUNK_BYTES)
    private var hasCarry = false

    override fun sniff(input: ExtractorInput): Boolean {
        val magic = ByteArray(4)
        if (!input.peekFully(magic, 0, 4, true)) return false
        return magic[0] == MAGIC[0] && magic[1] == MAGIC[1] && magic[2] == MAGIC[2] && magic[3] == MAGIC[3]
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        trackOutput = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!headerParsed) {
            val header = ByteArray(MELORA_DSD_HEADER_SIZE)
            if (!input.readFully(header, 0, header.size, true)) return Extractor.RESULT_END_OF_INPUT
            parseHeader(header)
            headerParsed = true
            val out = checkNotNull(output)
            val durationUs = Util.scaleLargeTimestamp(totalFrames, C.MICROS_PER_SECOND, dsdByteRate.toLong())
            out.seekMap(DsdSeekMap(dsdByteRate, channels, totalFrames, durationUs))
            out.endTracks()
            checkNotNull(trackOutput).format(
                Format.Builder()
                    .setSampleMimeType(MELORA_DSD_MIME_TYPE)
                    .setSampleRate(dsdByteRate)
                    .setChannelCount(channels)
                    .setAverageBitrate(dsdByteRate * channels * 8)
                    .setMaxInputSize(CHUNK_BYTES + channels)
                    .build(),
            )
            return Extractor.RESULT_CONTINUE
        }

        if (positionBytes >= payloadBytes) return Extractor.RESULT_END_OF_INPUT
        val remaining = payloadBytes - positionBytes
        val prefix = if (hasCarry) 1 else 0
        val toRead = minOf(CHUNK_BYTES.toLong() - prefix, remaining).toInt()
        val read = input.read(readBuffer, prefix, toRead)
        if (read == C.RESULT_END_OF_INPUT) return Extractor.RESULT_END_OF_INPUT
        if (read <= 0) return Extractor.RESULT_CONTINUE

        val available = prefix + read
        val aligned = (available / channels) * channels
        if (aligned == 0) {
            // Only possible for stereo when transport returns a single byte.
            hasCarry = available == 1
            return Extractor.RESULT_CONTINUE
        }

        val frameIndex = positionBytes / channels
        val timeUs = Util.scaleLargeTimestamp(frameIndex, C.MICROS_PER_SECOND, dsdByteRate.toLong())
        val track = checkNotNull(trackOutput)
        track.sampleData(ParsableByteArray(readBuffer, aligned), aligned)
        track.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, aligned, 0, null)
        positionBytes += aligned

        val leftover = available - aligned
        if (leftover > 0) {
            readBuffer[0] = readBuffer[aligned]
            hasCarry = true
        } else {
            hasCarry = false
        }
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        if (!headerParsed || channels <= 0) {
            positionBytes = 0L
            hasCarry = false
            return
        }
        val rawOffset = (position - MELORA_DSD_HEADER_SIZE).coerceIn(0L, payloadBytes)
        positionBytes = (rawOffset / channels) * channels
        hasCarry = false
    }

    override fun release() = Unit

    private fun parseHeader(header: ByteArray) {
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 4) {
            if (bb.get() != MAGIC[i]) throw IOException("Invalid MDSD magic")
        }
        val version = bb.int
        val rate = bb.int
        val ch = bb.int
        val frames = bb.long
        if (version != 1 || ch != 2 || !isValidDsdByteRate(rate) || frames <= 0L || frames > Long.MAX_VALUE / ch) {
            throw IOException("Invalid MDSD header: v=$version ch=$ch rate=$rate frames=$frames")
        }
        dsdByteRate = rate
        channels = ch
        totalFrames = frames
        payloadBytes = frames * ch
        positionBytes = 0L
        hasCarry = false
    }

    private class DsdSeekMap(
        private val dsdByteRate: Int,
        private val channels: Int,
        private val totalFrames: Long,
        private val durationUs: Long,
    ) : SeekMap {
        override fun isSeekable(): Boolean = true
        override fun getDurationUs(): Long = durationUs

        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val clampedTimeUs = timeUs.coerceIn(0L, durationUs)
            val targetFrame = Util.scaleLargeTimestamp(clampedTimeUs, dsdByteRate.toLong(), C.MICROS_PER_SECOND)
                .coerceIn(0L, totalFrames)
            val resolvedTimeUs = Util.scaleLargeTimestamp(targetFrame, C.MICROS_PER_SECOND, dsdByteRate.toLong())
            val position = MELORA_DSD_HEADER_SIZE + targetFrame * channels
            return SeekMap.SeekPoints(SeekPoint(resolvedTimeUs, position))
        }
    }

    private companion object {
        val MAGIC = "MDSD".toByteArray(Charsets.US_ASCII)
        const val CHUNK_BYTES = 16_384
    }
}
