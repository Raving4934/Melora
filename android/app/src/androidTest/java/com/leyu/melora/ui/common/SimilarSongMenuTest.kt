package com.leyu.melora.ui.common

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SimilarSongMenuTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun similarSongsActionWorksInAShortLargeFontDialog() {
        val song = fixtureSong()
        val opened = mutableListOf<OnlineSong>()
        show(mutableStateOf<OnlineSong?>(song)) { opened += it }
        compose.awaitStable(compose.onNodeWithText(song.name))
        compose.withDialogViewport(300, 220) {
            val action = compose.onNodeWithText(context.getString(R.string.recommendation_similar_title))
                .performScrollTo().assertHasClickAction()
            compose.awaitStable(action)
            action.performClick()
        }
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(listOf(song), opened) }
    }

    @Test fun audiobookAndUnknownArtistHaveNoSimilarSongsAction() {
        val book = fixtureSong(book = true).also { it.raw.put("albumName", "合成有声专辑") }
        val shown = mutableStateOf<OnlineSong?>(book)
        show(shown) { error("不应打开相似歌曲") }
        val action = compose.onNodeWithText(context.getString(R.string.recommendation_similar_title))
        compose.awaitStable(compose.onNodeWithText(book.albumName))
        action.assertDoesNotExist()

        val unknown = fixtureSong(artist = "未知歌手")
        compose.runOnIdle { shown.value = unknown }
        compose.awaitStable(compose.onNodeWithText(unknown.name))
        action.assertDoesNotExist()
    }

    private fun show(shown: androidx.compose.runtime.MutableState<OnlineSong?>, onOpen: (OnlineSong) -> Unit) {
        val shared = SongListState(mutableStateOf(emptyList()), mutableStateOf(false), mutableStateOf(null))
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(
                LocalSongListState provides shared,
                LocalOpenSimilarSongs provides onOpen,
                LocalDensity provides Density(density, fontScale = 1.6f),
            ) {
                MeloraTheme {
                    shown.value?.let { song ->
                        key(song.audioUid) { SongMoreSheet(song, onDismiss = { shown.value = null }) }
                    }
                }
            }
        }
    }

    private fun fixtureSong(artist: String = "合成歌手", book: Boolean = false): OnlineSong =
        OnlineSong(JSONObject().put("source", "fixture").put("songmid", artist)
            .put("name", if (book) "合成章节" else "音乐 $artist")
            .put("singer", artist).put("isBookChapter", book))
}
