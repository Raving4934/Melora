package com.leyu.melora.playback

import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import org.junit.Assert.assertEquals
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class ReplayGainTest {
    @Test
    fun trackAndAlbumApplyDifferentGainsAndRespectPeakLimits() {
        val gain = ReplayGain.fromMetadata(Metadata(
            VorbisComment("replaygain_track_gain", " +6.00 dB "),
            VorbisComment("ReplayGain_Track_Peak", "0.8"),
            VorbisComment("REPLAYGAIN_ALBUM_GAIN", "+3.00"),
            VorbisComment("REPLAYGAIN_ALBUM_PEAK", "1.25"),
        ))

        assertEquals(1f, gain.linearGain(ReplayGainMode.Off), 0f)
        assertEquals(1.25f, gain.linearGain(ReplayGainMode.Track), 1e-6f)
        assertEquals(0.8f, gain.linearGain(ReplayGainMode.Album), 1e-6f)
    }

    @Test
    fun albumWithoutGainFallsBackToTrackAndOneKnownPeakCanGuardPlayback() {
        val gain = ReplayGain.fromMetadata(Metadata(
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "6"),
            VorbisComment("REPLAYGAIN_ALBUM_PEAK", "0.9"),
        ))

        assertEquals(1f / 0.9f, gain.linearGain(ReplayGainMode.Track), 1e-6f)
        assertEquals(gain.linearGain(ReplayGainMode.Track), gain.linearGain(ReplayGainMode.Album), 0f)

        val oldAlbumPeak = ReplayGain.fromMetadata(Metadata(
            VorbisComment("REPLAYGAIN_ALBUM_GAIN", "3"),
            VorbisComment("REPLAYGAIN_ALBUM_PEAK", "0.8"),
            VorbisComment("REPLAYGAIN_TRACK_PEAK", "1.25"),
        ))
        assertEquals(0.8f, oldAlbumPeak.linearGain(ReplayGainMode.Album), 1e-6f)
    }

    @Test
    fun id3AndMp4FreeformUseTheirOwnTagNamesAndIgnoreOtherDescriptors() {
        val gain = ReplayGain.fromMetadata(Metadata(
            TextInformationFrame("TIT2", "REPLAYGAIN_TRACK_GAIN", listOf("+18 dB")),
            TextInformationFrame("TXXX", "ReplayGain_Track_Gain", listOf("error", "-6.00 DB")),
            TextInformationFrame("TXXX", "ReplayGain_Track_Gain", listOf("+12")),
            InternalFrame("com.example", "replaygain_album_gain", "+12 dB"),
            InternalFrame("com.apple.iTunes", "replaygain_album_gain", "-3 dB"),
        ))

        assertEquals(0.5011872f, gain.linearGain(ReplayGainMode.Track), 1e-6f)
        assertEquals(0.7079458f, gain.linearGain(ReplayGainMode.Album), 1e-6f)
    }

    @Test
    fun mp4KeyedMetadataReadsOnlyTextGainValues() {
        val gain = ReplayGain.fromMetadata(Metadata(
            MdtaMetadataEntry("replaygain_track_gain", "-6.0 dB".encodeToByteArray(),
                MdtaMetadataEntry.TYPE_INDICATOR_STRING),
            MdtaMetadataEntry("replaygain_album_gain", "+8.0 dB".encodeToByteArray(),
                MdtaMetadataEntry.TYPE_INDICATOR_FLOAT32),
        ))

        assertEquals(0.5011872f, gain.linearGain(ReplayGainMode.Track), 1e-6f)
        assertEquals(gain.linearGain(ReplayGainMode.Track), gain.linearGain(ReplayGainMode.Album), 0f)
    }

    @Test
    fun malformedOrMissingValuesLeaveTheOriginalLevel() {
        val gain = ReplayGain.fromMetadata(Metadata(
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "NaN"),
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "Infinity"),
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "1e300"),
            VorbisComment("REPLAYGAIN_ALBUM_GAIN", "+3 dB garbage"),
            VorbisComment("REPLAYGAIN_ALBUM_PEAK", "1.25"),
        ))
        val validGain = ReplayGain.fromMetadata(Metadata(
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "6 dB"),
            VorbisComment("REPLAYGAIN_TRACK_PEAK", "0"),
            VorbisComment("REPLAYGAIN_TRACK_PEAK", "-0.1"),
            VorbisComment("REPLAYGAIN_TRACK_PEAK", "Infinity"),
            VorbisComment("REPLAYGAIN_TRACK_PEAK", "0.9"),
        ))

        for (mode in ReplayGainMode.entries) {
            assertEquals(1f, gain.linearGain(mode), 0f)
            assertEquals(1f, ReplayGain.fromMetadata(null).linearGain(mode), 0f)
        }
        assertEquals(1f / 0.9f, validGain.linearGain(ReplayGainMode.Track), 1e-6f)
    }

    @Test
    fun opusGainUsesSignedFixedPointAndTheReplayGainReferenceLevel() {
        val tags = Metadata(
            VorbisComment("R128_TRACK_GAIN", "-32769"),
            VorbisComment("r128_track_gain", "-2816"),
            VorbisComment("R128_ALBUM_GAIN", "-2048"),
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "+3 dB"),
        )

        val opus = ReplayGain.fromMetadata(tags, MimeTypes.AUDIO_OPUS)
        assertEquals(0.5011872f, opus.linearGain(ReplayGainMode.Track), 1e-6f)
        assertEquals(0.7079458f, opus.linearGain(ReplayGainMode.Album), 1e-6f)
        val flac = ReplayGain.fromMetadata(tags, MimeTypes.AUDIO_FLAC)
        assertEquals(1.4125376f, flac.linearGain(ReplayGainMode.Track), 1e-6f)
        assertEquals(flac.linearGain(ReplayGainMode.Track), flac.linearGain(ReplayGainMode.Album), 0f)
    }
}
