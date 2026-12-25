package com.leyu.melora.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioOutputSignalFormatTest {
    @Test fun formatRateSummaryHandlesEmptySingleSmallSetAndRange() {
        assertEquals("", formatRateSummary(intArrayOf()))
        assertEquals("", formatRateSummary(intArrayOf(0, -1)))
        assertEquals("48 kHz", formatRateSummary(intArrayOf(48_000, 48_000)))
        assertEquals("44.1 / 48 kHz", formatRateSummary(intArrayOf(48_000, 44_100)))
        assertEquals("44.1 / 48 / 96 kHz", formatRateSummary(intArrayOf(96_000, 44_100, 48_000)))
        assertEquals(
            "16–384 kHz",
            formatRateSummary(intArrayOf(384_000, 16_000, 44_100, 48_000, 96_000, 192_000)),
        )
    }

    @Test fun formatBitDepthSummaryHandlesDedupeAndFloatFallback() {
        assertEquals("", formatBitDepthSummary(intArrayOf()))
        assertEquals("Float32", formatBitDepthSummary(intArrayOf(), hasFloat = true))
        assertEquals("16 bit", formatBitDepthSummary(intArrayOf(16, 16, 0)))
        assertEquals("16/24/32 bit", formatBitDepthSummary(intArrayOf(32, 16, 24), hasFloat = true))
    }

    @Test fun refreshCallbackTriggersAndResetsCleanly() {
        var calls = 0
        AudioOutputSignal.registerRefresh { calls++ }
        AudioOutputSignal.requestRefresh()
        assertEquals(1, calls)
        AudioOutputSignal.reset()
        AudioOutputSignal.requestRefresh()
        assertEquals(1, calls)
    }
}
