package com.leyu.melora.ui.search

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchLayoutTest {

    @Test
    fun baseChromeHeightMatchesTheRenderedSearchHeader() {
        for ((titleHeight, stackedHeight) in listOf(48.dp to 110.dp, 56.dp to 122.dp, 64.dp to 134.dp)) {
            assertEquals(stackedHeight, searchExpectedTopBarHeight(titleHeight, suggestionsVisible = false, inlineHeader = false))
            assertEquals(titleHeight, searchExpectedTopBarHeight(titleHeight, suggestionsVisible = false, inlineHeader = true))
        }
    }

    @Test
    fun suggestionPanelUsesTheMeasuredHeaderHeight() {
        assertNull(searchExpectedTopBarHeight(56.dp, suggestionsVisible = true, inlineHeader = false))
        assertNull(searchExpectedTopBarHeight(48.dp, suggestionsVisible = true, inlineHeader = true))
    }
}
