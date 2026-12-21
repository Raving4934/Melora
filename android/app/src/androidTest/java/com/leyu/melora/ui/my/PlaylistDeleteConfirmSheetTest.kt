package com.leyu.melora.ui.my

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaylistDeleteConfirmSheetTest {
    @get:Rule val compose = createComposeRule()

    private enum class Result { Dismissed, Confirmed }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val originalTheme = MeloraSettings.themeMode.value
    private val originalEInk = MeloraSettings.eInkMode.value
    private val originalAppearance = MeloraAppearance.mode
    private val open = mutableStateOf(true)
    private val results = mutableListOf<Result>()

    @After
    fun restoreAppearance() {
        compose.runOnIdle {
            open.value = false
            MeloraSettings.themeMode.value = originalTheme
            MeloraSettings.eInkMode.value = originalEInk
            MeloraAppearance.mode = originalAppearance
        }
    }

    private fun show(
        name: String,
        songCount: Int = 0,
        theme: ThemeMode = ThemeMode.Light,
        eInk: Boolean = false,
        fontScale: Float = 1f,
    ) {
        val songs = List(songCount) { index ->
            OnlineSong(
                JSONObject().put("source", "fixture").put("songmid", "$index").put("name", "测试歌曲")
                    .put("img", "fixture:cover"),
            )
        }
        val playlist = UserLibrary.UserPlaylist("fixture", name, songs)
        compose.runOnIdle {
            MeloraSettings.themeMode.value = theme
            MeloraSettings.eInkMode.value = eInk
        }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MeloraTheme {
                    if (open.value) PlaylistDeleteConfirmSheet(
                        playlist = playlist,
                        onDismiss = {
                            results += Result.Dismissed
                            open.value = false
                        },
                        onConfirm = {
                            results += Result.Confirmed
                            open.value = false
                        },
                    )
                }
            }
        }
        compose.waitUntil(5_000) {
            MeloraAppearance.isDark == (theme == ThemeMode.Dark && !eInk) && MeloraAppearance.isEInk == eInk
        }
        compose.awaitStable(inSheet(name))
    }

    private fun inSheet(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))
    private fun inSheet(resource: Int) = inSheet(context.getString(resource))

    private fun assertClosedWith(result: Result) {
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(listOf(result), results) }
    }

    @Test
    fun emptyPlaylistShowsNameAndWarningAndCanBeCancelled() {
        val name = "车载流行"
        show(name)

        inSheet(name).assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        inSheet(R.string.playlist_empty_label).assertIsDisplayed()
        inSheet(R.string.playlist_delete_empty_warning).assertIsDisplayed()
        inSheet(R.string.playlist_delete_warning).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.bottom_sheet_drag_handle))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
        val cancel = inSheet(R.string.playlist_delete_cancel).assertHasClickAction()
        val delete = inSheet(R.string.playlist_delete_action).assertHasClickAction()
        assertTrue(cancel.getUnclippedBoundsInRoot().run { bottom - top } >= 47.5.dp)
        assertTrue(delete.getUnclippedBoundsInRoot().run { bottom - top } >= 47.5.dp)

        cancel.assertIsDisplayed().performClick()
        assertClosedWith(Result.Dismissed)
    }

    @Test
    fun nonEmptyPlaylistShowsSongCountAndDownloadWarningInDarkMode() {
        val songCount = 2
        show(name = "深夜歌单", songCount = songCount, theme = ThemeMode.Dark)

        inSheet(context.resources.getQuantityString(R.plurals.playlist_song_count, songCount, songCount)).assertIsDisplayed()
        inSheet(R.string.playlist_delete_warning).assertIsDisplayed()
        inSheet(R.string.playlist_empty_label).assertDoesNotExist()
        inSheet(R.string.playlist_delete_action).assertIsDisplayed().performClick()
        assertClosedWith(Result.Confirmed)
    }

    @Test
    fun shortInkWindowWithLargeTextWrapsTheTitleAndCanScrollToBothActions() {
        val name = "下班路上循环播放的深夜爵士与轻音乐"
        show(name = name, songCount = 1, eInk = true, fontScale = 2f)

        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            val layouts = mutableListOf<TextLayoutResult>()
            inSheet(name).performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { readLayout ->
                    check(readLayout(layouts))
                }
            val title = layouts.single()
            assertTrue(title.lineCount > 1)
            assertFalse(title.hasVisualOverflow)
            inSheet(R.string.playlist_delete_warning).performScrollTo().assertIsDisplayed()
            inSheet(R.string.playlist_delete_cancel).performScrollTo().assertIsDisplayed().assertIsEnabled()
            inSheet(R.string.playlist_delete_action).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            assertClosedWith(Result.Confirmed)
        }
    }
}
