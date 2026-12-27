package com.leyu.melora.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.LocalFillFields
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class LocalFillSettingsInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val inDialog = hasAnyAncestor(isDialog())
    private val checkbox = inDialog and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)

    private fun openFieldSelection() {
        val title = "补全内容"
        val entry = hasText(title) and hasClickAction()
        compose.onNode(hasScrollAction()).performScrollToNode(entry)
        val row = compose.onNode(entry)
        compose.awaitStable(row)
        row.performClick()
        compose.awaitStable(compose.onNode(hasText(title) and inDialog))
    }

    private fun field(label: String) = compose.onNode(hasText(label) and checkbox)
    private fun action(label: String) = compose.onNode(hasText(label) and hasClickAction() and inDialog)
    private fun awaitSheetClosed() =
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }

    @Test
    fun fieldSelectionCanBeReviewedAndSavedInShortWindowWithLargeText() {
        val original = MeloraSettings.localFillFields.value
        val originalTheme = MeloraSettings.themeMode.value
        val originalEInk = MeloraSettings.eInkMode.value
        try {
            MeloraSettings.updateLocalFillFields(LocalFillFields.ALL)
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    MeloraTheme { SettingsPageContent(SettingsSubPage.LocalMusic, onBack = {}) }
                }
            }
            val lyrics = field("歌词")
            val save = action("保存")
            var savedFields = LocalFillFields.ALL
            for ((theme, ink) in listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Dark to true)) {
                compose.runOnIdle {
                    MeloraSettings.updateThemeMode(theme)
                    MeloraSettings.updateEInkMode(ink)
                }
                compose.waitUntil(5_000) {
                    MeloraAppearance.isEInk == ink && MeloraAppearance.isDark == (theme == ThemeMode.Dark && !ink)
                }
                openFieldSelection()
                compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                    save.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
                    field("歌手").performScrollTo().assertIsDisplayed().assertIsOn()
                    lyrics.performScrollTo().assertIsDisplayed()
                    val hadLyrics = savedFields and LocalFillFields.LYRICS != 0
                    if (hadLyrics) lyrics.assertIsOn() else lyrics.assertIsOff()
                    lyrics.performClick()
                    if (hadLyrics) lyrics.assertIsOff() else lyrics.assertIsOn()
                    compose.runOnIdle { assertEquals(savedFields, MeloraSettings.localFillFields.value) }
                    action("取消").performScrollTo().assertIsDisplayed()
                    save.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                    awaitSheetClosed()
                }
                savedFields = savedFields xor LocalFillFields.LYRICS
                assertEquals(savedFields, MeloraSettings.localFillFields.value)
            }

            compose.onNode(hasScrollAction()).performScrollToNode(hasText("优先获取逐字歌词"))
            compose.onNodeWithContentDescription("优先获取逐字歌词").assertIsEnabled()
        } finally {
            MeloraSettings.updateLocalFillFields(original)
            MeloraSettings.updateThemeMode(originalTheme)
            MeloraSettings.updateEInkMode(originalEInk)
        }
    }

    @Test
    fun fieldRowsProvideSingleCheckboxAndOnlySaveChangedSelection() {
        val original = MeloraSettings.localFillFields.value
        try {
            MeloraSettings.updateLocalFillFields(LocalFillFields.ALL)
            compose.setContent { MeloraTheme { SettingsPageContent(SettingsSubPage.LocalMusic, onBack = {}) } }
            openFieldSelection()
            compose.onAllNodes(checkbox, useUnmergedTree = true).assertCountEquals(5)
            val save = action("保存")
            val saveBounds = compose.awaitStable(save.performScrollTo().assertIsNotEnabled())
            val artist = field("歌手").performScrollTo().assertIsOn()
            val edgeOffset = with(compose.density) { 24.dp.toPx() }

            // 对勾消失后，原位置仍然可以点击，行和按钮保持原位。
            val artistBounds = compose.awaitStable(artist)
            artist.performTouchInput { click(Offset(edgeOffset, centerY)) }.assertIsOff()
            assertEquals(artistBounds, compose.awaitStable(artist))
            assertEquals(saveBounds, compose.awaitStable(save.performScrollTo().assertIsEnabled()))
            artist.performScrollTo().performTouchInput { click(Offset(width - edgeOffset, centerY)) }.assertIsOn()
            save.assertIsNotEnabled()

            artist.performClick().assertIsOff()
            action("取消").performScrollTo().assertIsEnabled().performClick()
            awaitSheetClosed()
            assertEquals(LocalFillFields.ALL, MeloraSettings.localFillFields.value)

            openFieldSelection()
            save.assertIsNotEnabled()
            for (label in listOf("歌手", "专辑", "年份", "封面", "歌词")) {
                field(label).performScrollTo().assertIsOn().performClick().assertIsOff()
            }
            save.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            awaitSheetClosed()
            assertEquals(0, MeloraSettings.localFillFields.value)
            compose.onNode(hasText("补全内容") and hasText("未选择补全内容")).assertIsDisplayed()
        } finally {
            MeloraSettings.updateLocalFillFields(original)
        }
    }

    @Test
    fun wordLyricsPreferenceCanBeChangedWithAutoFillOffInEachAppearance() {
        val originalEnabled = MeloraSettings.localAutoFillInfo.value
        val originalFields = MeloraSettings.localFillFields.value
        val originalPreference = MeloraSettings.localFillWordLyrics.value
        val originalTheme = MeloraSettings.themeMode.value
        val originalEInk = MeloraSettings.eInkMode.value
        try {
            MeloraSettings.updateLocalAutoFillInfo(false)
            MeloraSettings.updateLocalFillFields(LocalFillFields.ARTIST)
            MeloraSettings.updateLocalFillWordLyrics(true)
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                    MeloraTheme {
                        Box(Modifier.size(width = 300.dp, height = 220.dp)) {
                            SettingsPageContent(SettingsSubPage.LocalMusic, onBack = {})
                        }
                    }
                }
            }
            val title = "优先获取逐字歌词"
            val page = compose.onNode(hasScrollAction())
            val toggle = compose.onNodeWithContentDescription(title)
            for ((theme, ink) in listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Dark to true)) {
                compose.runOnIdle {
                    MeloraSettings.updateThemeMode(theme)
                    MeloraSettings.updateEInkMode(ink)
                }
                compose.waitUntil(5_000) {
                    MeloraAppearance.isEInk == ink && MeloraAppearance.isDark == (theme == ThemeMode.Dark && !ink)
                }
                page.performScrollToKey("local-lyrics-preference")
                toggle.performScrollTo()
                val bounds = compose.awaitStable(toggle)
                val expected = !MeloraSettings.localFillWordLyrics.value
                toggle.assertIsEnabled().performClick()
                assertEquals(bounds, compose.awaitStable(toggle))
                assertEquals("theme=$theme ink=$ink", expected, MeloraSettings.localFillWordLyrics.value)
                if (expected) toggle.assertIsOn() else toggle.assertIsOff()
                assertFalse(MeloraSettings.localAutoFillInfo.value)
                assertEquals(LocalFillFields.ARTIST, MeloraSettings.localFillFields.value)
            }
        } finally {
            MeloraSettings.updateLocalFillWordLyrics(originalPreference)
            MeloraSettings.updateLocalFillFields(originalFields)
            MeloraSettings.updateLocalAutoFillInfo(originalEnabled)
            MeloraSettings.updateThemeMode(originalTheme)
            MeloraSettings.updateEInkMode(originalEInk)
        }
    }

    @Test
    fun savingModeAndWifiRestrictionCanBeConfiguredBeforeTurningOnFill() {
        val originalEnabled = MeloraSettings.localAutoFillInfo.value
        val originalWriteFile = MeloraSettings.localFillWriteFile.value
        val originalWifiOnly = MeloraSettings.localFillWifiOnly.value
        try {
            MeloraSettings.updateLocalAutoFillInfo(false)
            MeloraSettings.updateLocalFillWriteFile(false)
            MeloraSettings.updateLocalFillWifiOnly(false)
            compose.setContent { MeloraTheme { LocalFillSettingsCard() } }
            compose.awaitStable(compose.onNodeWithText("保存方式"))
            compose.onNode(hasText("保存方式") and hasText("仅保存到曲库")).assertIsDisplayed().performClick()
            val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
            val writeFile = compose.onNode(hasText("同时写入音频文件") and radio)
            compose.awaitStable(writeFile)
            writeFile.performClick()
            compose.waitUntil(5_000) {
                MeloraSettings.localFillWriteFile.value && compose.onAllNodes(radio).fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithContentDescription("仅在 Wi-Fi 下补全").assertIsOff().performClick().assertIsOn()
            compose.onNodeWithContentDescription("播放时补全缺失信息").assertIsOff()
            assertFalse(MeloraSettings.localAutoFillInfo.value)
        } finally {
            MeloraSettings.updateLocalFillWriteFile(originalWriteFile)
            MeloraSettings.updateLocalFillWifiOnly(originalWifiOnly)
            MeloraSettings.updateLocalAutoFillInfo(originalEnabled)
        }
    }
}
