package com.leyu.melora.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSpeedPolicyTest {
    @Test
    fun supportedSpeedsAlwaysKeepOriginalPitch() {
        (2..12).map { it / 4f }.forEach { speed ->
            val parameters = pitchCorrectedPlaybackParameters(speed)
            assertEquals(speed, parameters.speed, 0.0001f)
            assertEquals(1f, parameters.pitch, 0.0001f)
        }
    }

    @Test
    fun speedIsClampedToTheSupportedRange() {
        assertEquals(0.5f, pitchCorrectedPlaybackParameters(0.1f).speed, 0.0001f)
        assertEquals(3f, pitchCorrectedPlaybackParameters(5f).speed, 0.0001f)
        assertEquals(1f, normalizePlaybackSpeed(Float.NaN), 0f)
        assertEquals(1f, normalizePlaybackSpeed(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1.2f, normalizePlaybackSpeed(1.2f), 0f)
    }
}
