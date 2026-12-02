package com.leyu.melora.ui.audiobook

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class BookBentoLayoutTest {
    @Test fun tabletHeaderFollowsTheAvailableCatalogWidth() {
        assertEquals(0, bookBentoColumns(559.dp, 800.dp))
        assertEquals(3, bookBentoColumns(560.dp, 800.dp))
        assertEquals(3, bookBentoColumns(939.dp, 800.dp))
        assertEquals(5, bookBentoColumns(940.dp, 800.dp))
    }

    @Test fun compactPhoneKeepsItsNarrowRecentCoverInBothOrientations() {
        assertEquals(0, bookBentoColumns(328.dp, 360.dp))
        assertEquals(0, bookBentoColumns(688.dp, 360.dp))
    }
}
