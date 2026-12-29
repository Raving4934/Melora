package com.leyu.melora.ui.discover

import androidx.compose.ui.unit.dp
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverLayoutTest {

    @Test
    fun featuredShelfAdaptsToWidthAndTextScale() {
        assertEquals(3, discoverPlaylistColumns(288.dp, 1f, false))
        assertEquals(2, discoverPlaylistColumns(288.dp, 1.5f, false))
        assertEquals(4, discoverPlaylistColumns(568.dp, 1f, false))
        assertEquals(6, discoverPlaylistColumns(866.dp, 1f, true))
    }

    @Test
    fun featuredPlaylistsFillTheWideLandscapePane() {
        assertTrue(usesWideDiscoverLayout(1040.dp, 1280.dp, 800.dp))
        assertTrue(usesWideDiscoverLayout(866.dp, 1116.dp, 800.dp))
        assertFalse(usesWideDiscoverLayout(865.dp, 1115.dp, 800.dp))
        assertFalse(usesWideDiscoverLayout(1040.dp, 1280.dp, 480.dp))
        assertFalse(usesWideDiscoverLayout(1040.dp, 1280.dp, 1600.dp))
        assertFalse(usesWideDiscoverLayout(1040.dp, 1280.dp, 800.dp, fontScale = 1.5f))
    }

    @Test
    fun featuredBooksOnlySplitWhenBothColumnsHaveEnoughRoom() {
        assertEquals(2, discoverBookColumns(640.dp, 1f, wideRoot = true))
        assertEquals(1, discoverBookColumns(639.dp, 1f, wideRoot = true))
        assertEquals(1, discoverBookColumns(800.dp, 1.5f, wideRoot = true))
        assertEquals(2, discoverBookColumns(960.dp, 1.5f, wideRoot = true))
        assertEquals(1, discoverBookColumns(960.dp, 1f, wideRoot = false))
    }

    @Test
    fun shortcutsMoveToTheBarBeforeThereIsRoomForTabletRecommendations() {
        assertEquals(DiscoverHeaderLayout.Compact, discoverHeaderLayout(623.dp, 800.dp, 1f))
        assertEquals(DiscoverHeaderLayout.Compact, discoverHeaderLayout(573.dp, 350.dp, 1f))
        assertEquals(DiscoverHeaderLayout.Landscape, discoverHeaderLayout(574.dp, 350.dp, 1f))
        assertEquals(DiscoverHeaderLayout.Landscape, discoverHeaderLayout(695.dp, 390.dp, 1.3f))
        assertEquals(DiscoverHeaderLayout.Landscape, discoverHeaderLayout(850.dp, 639.dp, 1f))
        assertEquals(DiscoverHeaderLayout.Tablet, discoverHeaderLayout(850.dp, 640.dp, 1f))
        assertEquals(DiscoverHeaderLayout.Tablet, discoverHeaderLayout(720.dp, 1120.dp, 1f))
        assertEquals(DiscoverHeaderLayout.Compact, discoverHeaderLayout(720.dp, 390.dp, 1.5f))
        assertEquals(DiscoverHeaderLayout.Tablet, discoverHeaderLayout(950.dp, 800.dp, 1.5f))
    }

    @Test
    fun dateInfoUsesOneSnapshotAtTheMonthBoundary() {
        val timeZone = TimeZone.getTimeZone("UTC")

        assertEquals(
            DiscoverDateInfo(day = "31", month = "Dec"),
            discoverDateInfo(utcDate(2026, Calendar.DECEMBER, 31, 23, 59, 59), timeZone),
        )
        assertEquals(
            DiscoverDateInfo(day = "01", month = "Jan"),
            discoverDateInfo(utcDate(2027, Calendar.JANUARY, 1, 0, 0, 0), timeZone),
        )
    }

    private fun utcDate(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
    ) = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
        set(year, month, day, hour, minute, second)
        set(Calendar.MILLISECOND, 0)
    }.time
}
