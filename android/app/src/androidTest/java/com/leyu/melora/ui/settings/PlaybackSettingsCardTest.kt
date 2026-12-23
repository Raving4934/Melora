package com.leyu.melora.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PlaybackSettingsCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun deviceChangesKeepTheSamePlaybackEntryAndTouchBounds() {
        val artwork = mutableStateOf(PlaybackArtwork.Wave)
        var clicks = 0
        compose.setContent {
            MeloraTheme {
                Box(Modifier.width(300.dp)) {
                    PlaybackSettingsCard(artwork.value) { clicks++ }
                }
            }
        }
        val entry = compose.onNode(hasClickAction() and hasText(SettingsSubPage.Playback.title))
        val bounds = entry.fetchSemanticsNode().boundsInRoot
        PlaybackArtwork.entries.forEach { device ->
            compose.runOnIdle { artwork.value = device }
            assertEquals(bounds, entry.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
            entry.performClick()
        }
        val original = MeloraSettings.eInkMode.value
        val appearance = MeloraAppearance.mode
        try {
            compose.runOnIdle { MeloraSettings.updateEInkMode(true) }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            assertEquals(bounds, entry.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
            entry.performClick()
            compose.runOnIdle { assertEquals(PlaybackArtwork.entries.size + 1, clicks) }
        } finally {
            compose.runOnIdle { MeloraSettings.updateEInkMode(original) }
            compose.runOnIdle { MeloraAppearance.mode = appearance }
        }
    }
}
