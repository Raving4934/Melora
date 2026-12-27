package com.leyu.melora.ui.local

import android.os.Looper
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalSongsContent
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.SongListState
import com.leyu.melora.ui.common.SongSelectionState
import com.leyu.melora.ui.theme.MeloraTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalSearchSelectionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun changingKeywordEndsSelectionAndLimitsActionsToTheNewResults() {
        val alpha = probeSong(0, "蓝鲸回声")
        val beta = probeSong(1, "枫叶散步")
        val content = LocalSongsContent(listOf(alpha, beta))
        val query = TextFieldState(initialText = "蓝鲸")
        val selection = SongSelectionState()
        val shared = SongListState(mutableStateOf(content.songs), mutableStateOf(false), mutableStateOf(null))
        var added: List<String>? = null
        compose.setContent {
            val actualWindow = LocalWindowInfo.current
            val phoneSize = with(LocalDensity.current) { IntSize(390.dp.roundToPx(), 800.dp.roundToPx()) }
            val phone = object : WindowInfo by actualWindow {
                override val containerSize = phoneSize
            }
            MeloraTheme {
                CompositionLocalProvider(LocalSongListState provides shared, LocalWindowInfo provides phone) {
                    LocalSearchPage(
                        content = content,
                        queryState = query,
                        onCancel = {},
                        selection = selection,
                        onOpenSortSheet = {},
                        onMore = {},
                        onDeleteSelection = {},
                        onAddToPlaylist = { added = it.map { song -> song.songmid } },
                    )
                }
            }
        }

        val add = compose.onNodeWithText("添加到歌单")
        compose.awaitStable(compose.onNodeWithText(alpha.title))
        compose.onNodeWithContentDescription("批量管理").performClick()
        compose.onNodeWithText(alpha.title).performClick()
        compose.onNodeWithText("已选中 1 项").assertIsDisplayed()
        add.assertIsEnabled()

        compose.onNode(hasSetTextAction()).performTextReplacement("枫叶")
        compose.awaitStable(compose.onNodeWithText(beta.title))
        compose.onNodeWithText(alpha.title).assertDoesNotExist()
        compose.onNodeWithText(beta.title).assertIsDisplayed()
        compose.onNodeWithText("已选中 1 项").assertDoesNotExist()
        add.assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptySet<String>(), selection.selectedUids) }

        compose.onNodeWithContentDescription("批量管理").performClick()
        compose.onNodeWithText("全选").performClick()
        compose.onNodeWithText("已选中 1 项").assertIsDisplayed()
        add.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(beta.id), added) }
        compose.onNode(hasSetTextAction()).performTextReplacement("")
        add.assertDoesNotExist()
        compose.runOnIdle { assertEquals(false, selection.active) }
    }

    @Test fun slowFilterCannotPublishAfterNewInputOrAClear() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val alpha = probeSong(0, "蓝鲸回声")
        val beta = probeSong(1, "枫叶散步")
        val songs = object : AbstractList<LocalSong>() {
            override val size = 2
            override fun get(index: Int): LocalSong {
                check(Looper.myLooper() != Looper.getMainLooper())
                if (started.count > 0) {
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                return if (index == 0) alpha else beta
            }
        }
        val query = TextFieldState("蓝鲸")
        val selection = SongSelectionState()
        var shown: List<LocalSong>? = null
        compose.setContent {
            val results = rememberLocalSearchResults(songs, query, selection)
            SideEffect { shown = results?.songs }
        }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            compose.runOnIdle { query.setTextAndPlaceCursorAtEnd(" 枫叶 ") }
            compose.waitUntil(5_000) { shown?.firstOrNull() === beta }
        } finally {
            release.countDown()
        }
        compose.runOnIdle {
            assertEquals(listOf(beta), shown)
            query.setTextAndPlaceCursorAtEnd("")
        }
        compose.runOnIdle { assertTrue(shown === songs) }
    }

    @Test fun sameQueryFollowsRetaggingReorderingAndLibraryReplacement() {
        val first = probeSong(0, "蓝鲸")
        val second = probeSong(1, "蓝鲸回声")
        val library = mutableStateOf(listOf(first, second))
        val query = TextFieldState("蓝鲸")
        val selection = SongSelectionState()
        var shown: LocalMatches? = null
        compose.setContent {
            val results = rememberLocalSearchResults(library.value, query, selection)
            SideEffect { shown = results }
        }
        fun expect(vararg songs: LocalSong) = compose.waitUntil(5_000) {
            shown?.isCurrent(query.text, library.value) == true && shown?.songs == songs.toList()
        }
        expect(first, second)
        compose.runOnIdle { library.value = listOf(second, first) }
        expect(second, first)
        compose.runOnIdle { library.value = listOf(second.copy(title = "风"), first) }
        expect(first)
        compose.runOnIdle { library.value = emptyList() }
        expect()
        compose.runOnIdle { library.value = listOf(second) }
        expect(second)
    }

    @Test fun compactSearchKeepsOldRowsVisibleWithActionsDisabled() {
        assertStaleResultsAreReadOnly(inline = false)
    }

    @Test fun inlineSearchKeepsOldRowsVisibleWithActionsDisabled() {
        assertStaleResultsAreReadOnly(inline = true)
    }

    private fun assertStaleResultsAreReadOnly(inline: Boolean) {
        val alpha = probeSong(0, "蓝鲸回声")
        val beta = probeSong(1, "枫叶散步")
        val blockFilter = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val songs = object : AbstractList<LocalSong>() {
            override val size = 2
            override fun get(index: Int): LocalSong {
                if (blockFilter.get() && Looper.myLooper() != Looper.getMainLooper()) {
                    entered.countDown()
                    check(release.await(15, TimeUnit.SECONDS))
                }
                return if (index == 0) alpha else beta
            }
        }
        val content = LocalSongsContent(songs)
        val query = TextFieldState("蓝鲸")
        val selection = SongSelectionState()
        val shared = SongListState(mutableStateOf(songs), mutableStateOf(false), mutableStateOf(null))
        var moreClicks = 0
        val onMore: (LocalSong) -> Unit = { moreClicks++ }
        compose.setContent {
            val host = LocalWindowInfo.current
            val size = if (inline) IntSize(1024, 720) else IntSize(390, 800)
            val density = Density(minOf(host.containerSize.width.toFloat() / size.width,
                host.containerSize.height.toFloat() / size.height).coerceAtLeast(0.1f))
            val window = object : WindowInfo by host {
                override val containerSize = with(density) {
                    IntSize(size.width.dp.roundToPx(), size.height.dp.roundToPx())
                }
            }
            MeloraTheme {
                CompositionLocalProvider(
                    LocalSongListState provides shared, LocalWindowInfo provides window, LocalDensity provides density,
                ) {
                    if (inline) {
                        LocalSongsListContent(
                            content = content, selection = selection, listState = rememberLazyGridState(),
                            onOpenDrawer = null, onOpenSearch = {}, onOpenSortSheet = {},
                            onMore = onMore, onDeleteSelection = {}, onAddToPlaylist = {},
                            pullEnabled = false, refreshing = false, onRefresh = {},
                            inlineQuery = query, songLayout = LocalSongLayout.Single,
                        )
                    } else {
                        LocalSearchPage(
                            content = content, queryState = query, onCancel = {}, selection = selection,
                            onOpenSortSheet = {}, onMore = onMore, onDeleteSelection = {}, onAddToPlaylist = {},
                        )
                    }
                }
            }
        }

        val oldRow = compose.onNodeWithText(alpha.title)
        val shuffle = compose.onNodeWithContentDescription("随机播放全部")
        val batch = compose.onNodeWithContentDescription("批量管理")
        val more = compose.onNodeWithContentDescription("更多")
        val controls = listOf(oldRow, shuffle, batch, more) + if (inline) {
            listOf(
                compose.onNodeWithText("播放全部"),
                compose.onNodeWithContentDescription("定位当前播放"),
                compose.onNodeWithContentDescription("下一首播放"),
            )
        } else emptyList()
        compose.awaitStable(oldRow)
        controls.forEach { it.assertIsDisplayed().assertIsEnabled() }
        val rowBounds = oldRow.getUnclippedBoundsInRoot()
        val shuffleBounds = shuffle.getUnclippedBoundsInRoot()
        val previous = PlaybackController.state.value
        try {
            compose.runOnIdle {
                blockFilter.set(true)
                query.setTextAndPlaceCursorAtEnd("枫叶")
            }
            compose.waitUntil(5_000) { entered.count == 0L }
            controls.forEach { it.assertIsDisplayed().assertIsNotEnabled().performTouchInput { click() } }
            assertEquals(rowBounds, oldRow.getUnclippedBoundsInRoot())
            assertEquals(shuffleBounds, shuffle.getUnclippedBoundsInRoot())
            compose.runOnIdle {
                val playback = PlaybackController.state.value
                assertEquals(previous.queue, playback.queue)
                assertEquals(previous.pendingQueueId, playback.pendingQueueId)
                assertEquals(previous.notice, playback.notice)
                assertEquals(false, selection.active)
                assertEquals(0, moreClicks)
            }
        } finally {
            release.countDown()
        }
        val newRow = compose.onNodeWithText(beta.title)
        compose.awaitStable(newRow)
        newRow.assertIsDisplayed().assertIsEnabled()
        shuffle.assertIsEnabled()
        batch.assertIsEnabled()
    }

    private fun probeSong(index: Int, title: String) =
        LocalSong(
            id = "local-selection-$index",
            uri = "file:///test/Recorded Track $index.flac",
            title = title,
            artist = "Test Artist ${index % 53}",
            album = "Test Album ${index % 97}",
            durationMs = 210_000,
            sizeBytes = 12_000_000,
            mimeType = "audio/flac",
            sampleRate = 44_100,
            bitrate = 810_000,
            modifiedAt = index.toLong(),
            addedAt = index.toLong(),
            folder = "LocalLibrary",
        )
}
