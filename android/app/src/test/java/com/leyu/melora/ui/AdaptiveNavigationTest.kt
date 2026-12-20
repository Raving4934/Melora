package com.leyu.melora.ui

import androidx.compose.ui.unit.dp
import com.leyu.melora.ui.theme.WindowLayout
import com.leyu.melora.ui.theme.windowLayout
import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveNavigationTest {
    @Test
    fun smallLandscapeKeepsNavigationButUsesSingleColumnContent() {
        assertEquals(WindowLayout.Expanded, windowLayout(960.dp, 640.dp))
        assertEquals(WindowLayout.Expanded, windowLayout(1040.dp, 639.9.dp))
        assertEquals(WindowLayout.Expanded, windowLayout(1280.dp, 800.dp))
        for ((width, height) in listOf(959 to 640, 960 to 639, 960 to 600, 840 to 480)) {
            assertEquals(WindowLayout.SmallLandscape, windowLayout(width.dp, height.dp))
        }
        for ((width, height) in listOf(839 to 600, 600 to 480, 800 to 1280, 1024 to 1366, 1000 to 1000)) {
            assertEquals(WindowLayout.Medium, windowLayout(width.dp, height.dp))
        }
    }

    @Test
    fun splitAndPhoneWindowsStayCompactEvenWhenWide() {
        for ((width, height) in listOf(1280 to 479, 792 to 410, 680 to 350, 599 to 800, 300 to 220)) {
            assertEquals(WindowLayout.Compact, windowLayout(width.dp, height.dp))
        }
    }
}
