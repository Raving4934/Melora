package com.leyu.melora.ui.search

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchLayoutTest {

    @Test
    fun baseChromeHeightMatchesTheRenderedSearchHeader() {
        assertEquals(134.dp, SearchChromeHeaderHeight)
        assertEquals(
            SearchChromeHeaderHeight,
            searchExpectedTopBarHeight(suggestionsVisible = false, inlineHeader = false),
        )
        assertEquals(64.dp, searchExpectedTopBarHeight(suggestionsVisible = false, inlineHeader = true))
    }

    @Test
    fun suggestionPanelUsesTheMeasuredHeaderHeight() {
        assertNull(searchExpectedTopBarHeight(suggestionsVisible = true, inlineHeader = false))
        assertNull(searchExpectedTopBarHeight(suggestionsVisible = true, inlineHeader = true))
    }
}
