package com.leyu.melora.ui.audiobook

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class BookBentoLayoutTest {
    @Test fun shortcutColumnsFollowTheAvailablePaneWidth() {
        assertEquals(1, bookShortcutColumns(95.dp, 1f))
        assertEquals(2, bookShortcutColumns(96.dp, 1f))
        assertEquals(2, bookShortcutColumns(143.dp, 1f))
        assertEquals(3, bookShortcutColumns(144.dp, 1f))
        assertEquals(3, bookShortcutColumns(287.dp, 1f))
        assertEquals(6, bookShortcutColumns(287.6.dp, 1f))
        assertEquals(6, bookShortcutColumns(288.dp, 1f))
        assertEquals(6, bookShortcutColumns(759.dp, 1f))
        assertEquals(3, bookShortcutColumns(760.dp, 1f))
    }

    @Test fun emptyShelfUsesTheWholeWidthEvenOnATablet() {
        assertEquals(6, bookShortcutColumns(1040.dp, 1f, hasRecent = false))
        assertEquals(6, bookShortcutColumns(288.dp, 1f, hasRecent = false))
        assertEquals(2, bookShortcutColumns(246.dp, 1.8f, hasRecent = false))
    }

    @Test fun recentCardShowsTheEpisodeInsteadOfRepeatingTheBookTitle() {
        val title = recentBookTitle("道诡异仙 | 精品声音 | 多人剧")
        assertEquals("道诡异仙", title)
        assertEquals("第116集 · 祆景教", recentChapterLabel(title, "《道诡异仙》第116集-祆景教"))
        assertEquals("第27集", recentChapterLabel(title, "第27集"))
        assertEquals("《其他书》序章", recentChapterLabel(title, "《其他书》序章"))
        assertEquals("剑来", recentBookTitle("《剑来》｜多人剧"))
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

    @Test fun largeTextMovesTheBreakpointsToPreserveSpaceForLabels() {
        assertEquals(1, bookShortcutColumns(180.dp, 2f))
        assertEquals(2, bookShortcutColumns(192.dp, 2f))
        assertEquals(3, bookShortcutColumns(300.dp, 2f))
        assertEquals(6, bookShortcutColumns(576.dp, 2f))
        assertEquals(6, bookShortcutColumns(1040.dp, 2f))
        assertEquals(3, bookShortcutColumns(1520.dp, 2f))
    }
}
