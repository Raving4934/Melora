package com.leyu.melora.ui.audiobook

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookBentoLayoutTest {
    @Test fun searchAndLibraryShareOneSlotWhenThePaneFitsBoth() {
        assertFalse(supportsBookSearchCard(659.dp, 1f))
        assertTrue(supportsBookSearchCard(660.dp, 1f))
        assertFalse(supportsBookSearchCard(920.dp, 1.5f))
        assertTrue(supportsBookSearchCard(990.dp, 1.5f))
    }

    @Test fun shortcutsFollowTheAvailablePaneWidth() {
        assertEquals(2, bookShortcutColumns(328.dp, 1f))
        assertEquals(2, bookShortcutColumns(559.dp, 1f))
        assertEquals(3, bookShortcutColumns(560.dp, 1f))
        assertEquals(3, bookShortcutColumns(999.dp, 1f))
        assertEquals(6, bookShortcutColumns(1000.dp, 1f))
    }

    @Test fun recommendationsScaleWithContentWidthAndFontSize() {
        assertEquals(2, bookPreviewColumns(268.dp, 1f))
        assertEquals(3, bookPreviewColumns(288.dp, 1f))
        assertEquals(3, bookPreviewColumns(328.dp, 1f))
        assertEquals(3, bookPreviewColumns(392.dp, 1f))
        assertEquals(4, bookPreviewColumns(560.dp, 1f))
        assertEquals(5, bookPreviewColumns(768.dp, 1f))
        assertEquals(7, bookPreviewColumns(1040.dp, 1f))
        assertEquals(8, bookPreviewColumns(1280.dp, 1f))
        assertEquals(2, bookPreviewColumns(328.dp, 1.5f))
        assertEquals(3, bookPreviewColumns(768.dp, 1.8f))
    }

    @Test fun largeTextUsesFewerColumnsBeforeTitlesAreClipped() {
        assertEquals(1, bookShortcutColumns(180.dp, 2f))
        assertEquals(2, bookShortcutColumns(300.dp, 2f))
        assertEquals(2, bookShortcutColumns(1040.dp, 2f))
        assertEquals(3, bookShortcutColumns(1120.dp, 2f))
    }
}
