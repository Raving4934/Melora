package com.leyu.melora.ui.playlist

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistSortingTest {
    @Test fun verifiedListsExposeHotAndNewAndHonorTheSavedPreference() {
        for ((source, category) in listOf("kg" to "", "kg" to "10", "kw" to "")) {
            val hot = playlistSorting(source, category, 0)
            val newest = playlistSorting(source, category, 1)
            assertEquals(listOf(PlaylistSort.Hot, PlaylistSort.New), hot.options)
            assertEquals(hot.options, newest.options)
            assertEquals("hot", hot.selected.id)
            assertEquals("new", newest.selected.id)
        }
    }

    @Test fun kuwoCategoriesCannotPretendToSortAndDoNotConsumeTheNewPreference() {
        for (category in listOf("173-10000", "140-43")) {
            val categorySorting = playlistSorting("kw", category, 1)
            assertEquals(listOf(PlaylistSort.Hot), categorySorting.options)
            assertEquals("hot", categorySorting.selected.id)
        }
        assertEquals("new", playlistSorting("kw", "", 1).selected.id)
    }

    @Test fun singleOrderPlatformsUseTheirOwnDefaultWithANewPreference() {
        for ((source, expected) in listOf("tx" to "hot", "wy" to "hot", "mg" to "recommend")) {
            val sorting = playlistSorting(source, "", 1)
            assertEquals(1, sorting.options.size)
            assertEquals(expected, sorting.selected.id)
            assertEquals(sorting.options.single(), sorting.selected)
        }
        assertEquals("new", playlistSorting("kg", "", 1).selected.id)
    }

    @Test fun anInvalidRestoredPreferenceStillSelectsAVisibleValidOrder() {
        for (preference in listOf(-1, 2)) {
            assertEquals(PlaylistSort.Hot, playlistSorting("kg", "", preference).selected)
            assertEquals(PlaylistSort.Recommended, playlistSorting("mg", "", preference).selected)
        }
    }
}
