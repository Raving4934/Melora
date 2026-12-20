package com.leyu.melora.ui.leaderboard

import org.junit.Assert.assertEquals
import org.junit.Test

class LeaderboardLayoutTest {
    @Test fun shortWindowKeepsReadableCardsWithoutTheLargeHeader() {
        assertEquals(FeaturedBoardLayout.CompactGrid, leaderboardFeaturedLayout(960f, compact = true))
        assertEquals(FeaturedBoardLayout.List, leaderboardFeaturedLayout(480f, compact = true))
    }

    @Test
    fun phoneAndNarrowPaneKeepFeaturedBoardsInOneColumn() {
        listOf(-40f, 0f, 288f, 328f, 430f, 539f).forEach { width ->
            assertEquals(FeaturedBoardLayout.List, leaderboardFeaturedLayout(width))
        }
    }

    @Test
    fun portraitTabletFitsFullSizeBoardsAndNarrowerPanesUseCompactCards() {
        assertEquals(FeaturedBoardLayout.CompactGrid, leaderboardFeaturedLayout(540f))
        assertEquals(FeaturedBoardLayout.CompactGrid, leaderboardFeaturedLayout((800 - 208 - 32).toFloat()))
        assertEquals(FeaturedBoardLayout.CompactGrid, leaderboardFeaturedLayout(767f))
        assertEquals(FeaturedBoardLayout.Grid, leaderboardFeaturedLayout((800 - 32).toFloat()))
    }

    @Test
    fun adjustedLargeContentFitsAllThreeFeaturedBoards() {
        assertEquals(FeaturedBoardLayout.Grid, leaderboardFeaturedLayout((1_280 - 208 - 32).toFloat()))
        assertEquals(FeaturedBoardLayout.Grid, leaderboardFeaturedLayout(3_072f))
    }

    @Test
    fun accessibilityFontScaleReservesSpaceBeforeUsingTheGrid() {
        assertEquals(FeaturedBoardLayout.List, leaderboardFeaturedLayout(560f, fontScale = 1.6f))
        assertEquals(FeaturedBoardLayout.Grid, leaderboardFeaturedLayout(1_040f, fontScale = 1.6f))
    }

    @Test
    fun phoneContentKeepsThreeGenreColumns() {
        assertEquals(3, leaderboardGenreColumnCount(328f))
        assertEquals(3, leaderboardGenreColumnCount(430f))
    }

    @Test
    fun widerContentAddsGenreColumnsWithoutASixColumnCap() {
        assertEquals(4, leaderboardGenreColumnCount(552f))
        assertEquals(5, leaderboardGenreColumnCount(692f))
        assertEquals(6, leaderboardGenreColumnCount(832f))
        assertEquals(6, leaderboardGenreColumnCount(971f))
        assertEquals(7, leaderboardGenreColumnCount(972f))
        assertEquals(8, leaderboardGenreColumnCount(1_200f))
        assertEquals(22, leaderboardGenreColumnCount(3_072f))
    }

    @Test
    fun narrowOrNegativeContentNeverProducesFewerThanThreeColumns() {
        assertEquals(3, leaderboardGenreColumnCount(0f))
        assertEquals(3, leaderboardGenreColumnCount(-40f))
    }
}
