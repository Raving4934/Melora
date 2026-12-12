package com.leyu.melora.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSpeedPolicyTest {
    @Test
    fun supportedSpeedsAlwaysKeepOriginalPitch() {
        (5..20).map { it / 10f }.forEach { speed ->
            val parameters = pitchCorrectedPlaybackParameters(speed)
            assertEquals(speed, parameters.speed, 0f)
            assertEquals(1f, parameters.pitch, 0f)
        }
    }

    @Test
    fun speedIsClampedToTheSupportedRange() {
        assertEquals(0.5f, pitchCorrectedPlaybackParameters(0.1f).speed, 0f)
        assertEquals(2f, pitchCorrectedPlaybackParameters(5f).speed, 0f)
        assertEquals(1f, normalizePlaybackSpeed(Float.NaN), 0f)
        assertEquals(1f, normalizePlaybackSpeed(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, normalizePlaybackSpeed(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun legacySpeedsRoundToTheNearestTenth() {
        for ((legacy, expected) in listOf(
            0.75f to 0.8f,
            1.24f to 1.2f,
            1.25f to 1.3f,
            1.75f to 1.8f,
            2.25f to 2f,
            3f to 2f,
        )) {
            assertEquals("旧倍速 ${legacy}×", expected, normalizePlaybackSpeed(legacy), 0f)
        }
    }
}
