package com.leyu.melora.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheBudgetTest {
    @Test fun categoryLimitsAreCapsNotReservations() {
        val limits = cacheLimits(1024)
        val free = 4096 * CACHE_MIB
        assertEquals(1024 * CACHE_MIB, limits.audioAllowance(0, 0, free))
        assertEquals(924 * CACHE_MIB, limits.audioAllowance(100 * CACHE_MIB, 950 * CACHE_MIB, free))
        assertEquals(1024 * CACHE_MIB, limits.audioAllowance(0, 924 * CACHE_MIB, free))
        assertEquals(0L, limits.audioAllowance(1200 * CACHE_MIB, 0, free))
    }

    @Test fun customLimitsScaleWithoutFloorOrOverflow() {
        for ((mb, expected) in listOf(
            1024 to listOf(160, 64, 24, 8),
            5120 to listOf(768, 176, 64, 16),
            10240 to listOf(1024, 256, 96, 32),
            0 to listOf(1024, 256, 96, 32),
        )) {
            val limits = cacheLimits(mb)
            assertEquals(expected.map { it * CACHE_MIB }, listOf(limits.imageBytes,
                limits.localCoverBytes + limits.thumbnailBytes, limits.lyricBytes, limits.pageBytes))
        }
        assertEquals(Int.MAX_VALUE * CACHE_MIB, cacheLimits(Int.MAX_VALUE).totalBytes)
        for (mb in 1..10240) {
            val b = cacheLimits(mb)
            val sum = b.imageBytes + b.localCoverBytes + b.thumbnailBytes + b.lyricBytes + b.pageBytes + b.mp3IndexBytes
            assertTrue(sum in 1L until b.totalBytes)
            assertTrue(b.imageBytes <= cacheLimits(mb + 1).imageBytes)
        }
    }

    @Test fun mp3IndexCapScalesWithBudgetAndStaysBounded() {
        assertEquals(8 * 1024L, cacheLimits(1).mp3IndexBytes)
        assertEquals(4 * CACHE_MIB, cacheLimits(512).mp3IndexBytes)
        assertEquals(8 * CACHE_MIB, cacheLimits(1024).mp3IndexBytes)
        assertEquals(8 * CACHE_MIB, cacheLimits(10240).mp3IndexBytes)
        assertEquals(8 * CACHE_MIB, cacheLimits(0).mp3IndexBytes)
    }

    @Test fun unlimitedStillProtectsFreeStorage() {
        val budget = cacheLimits(0)
        assertEquals(Long.MAX_VALUE, budget.totalBytes)
        val audio = 17 * 1024 * CACHE_MIB
        assertTrue(budget.audioAllowance(450 * CACHE_MIB, audio, 2048 * CACHE_MIB) > audio)
        assertEquals(audio - 56 * CACHE_MIB, budget.audioAllowance(0, audio, 200 * CACHE_MIB))
        assertEquals(0L, budget.audioAllowance(0, 0, 0))
    }
}
