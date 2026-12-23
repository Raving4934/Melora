package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 验证真实容器标签最终到达播放器读取的 Format.metadata，不启动音频输出。 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class ReplayGainExtractorInstrumentedTest {
    @Test
    fun readsFlacCommentsMp3UserTextAndMp4Metadata() {
        assertTaggedGain("gain.flac", FlacExtractor(), MimeTypes.AUDIO_FLAC, 1.25f)
        assertTaggedGain("gain.mp3", Mp3Extractor(), MimeTypes.AUDIO_MPEG, 1.25f)
        assertTaggedGain("gain.m4a", Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED), MimeTypes.AUDIO_AAC, 1.25f)
    }

    @Test
    fun readsR128GainFromOpusComments() {
        assertTaggedGain("gain.opus", OggExtractor(), MimeTypes.AUDIO_OPUS, 0.5011872f)
    }

    private fun assertTaggedGain(name: String, extractor: Extractor, mime: String, expectedTrack: Float) {
        val context = InstrumentationRegistry.getInstrumentation().context
        val bytes = context.assets.open("audio/replay-gain/$name").use { it.readBytes() }
        val format = readAudioFormat(extractor, bytes)
        assertEquals(name, mime, format.sampleMimeType)
        val gain = ReplayGain.fromMetadata(format.metadata, format.sampleMimeType)
        assertEquals(name, expectedTrack, gain.linearGain(ReplayGainMode.Track), 1e-6f)
        assertEquals(name, 0.7079458f, gain.linearGain(ReplayGainMode.Album), 1e-6f)
    }

    private fun readAudioFormat(extractor: Extractor, bytes: ByteArray): Format {
        fun input(position: Int): DefaultExtractorInput {
            var offset = position
            return DefaultExtractorInput(DataReader { target, start, length ->
                val count = minOf(length, bytes.size - offset)
                if (count <= 0) {
                    C.RESULT_END_OF_INPUT
                } else {
                    bytes.copyInto(target, start, offset, offset + count)
                    offset += count
                    count
                }
            }, position.toLong(), bytes.size.toLong())
        }

        var format: Format? = null
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput =
                object : TrackOutput by DiscardingTrackOutput() {
                    override fun format(value: Format) {
                        if (type == C.TRACK_TYPE_AUDIO) format = value
                    }
                }

            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        try {
            var extractorInput = input(0)
            val seek = PositionHolder()
            while (format == null) {
                when (extractor.read(extractorInput, seek)) {
                    Extractor.RESULT_END_OF_INPUT -> break
                    Extractor.RESULT_SEEK -> extractorInput = input(seek.position.toInt())
                }
            }
            return checkNotNull(format)
        } finally {
            extractor.release()
        }
    }
}
