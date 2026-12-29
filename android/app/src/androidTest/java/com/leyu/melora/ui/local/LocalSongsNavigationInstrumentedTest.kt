package com.leyu.melora.ui.local

import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.LocalPlaybackFile
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalSongIndexLabels
import com.leyu.melora.playback.local.LocalSongsContent
import com.leyu.melora.playback.local.LocalSortField
import com.leyu.melora.playback.local.sortLocalSongs
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.SongSelectionState
import com.leyu.melora.ui.common.SongListState
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertSame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalSongsNavigationInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var list: LazyGridState
    private val selection = SongSelectionState()
    private val field = mutableStateOf(LocalSortField.FileName)
    private val songs = mutableStateOf(LocalSongIndexLabels.flatMap { label ->
        (1..5).map { number ->
            LocalSong(
                id = "$label-$number", uri = "file:///nonexistent/$label-$number.mp3",
                title = "$label song $number", artist = "测试歌手", album = "测试专辑",
                durationMs = 120_000, sizeBytes = number.toLong(), mimeType = "audio/mpeg",
                sampleRate = 44_100, bitrate = 320_000, modifiedAt = 1, addedAt = 1, folder = "/nonexistent",
            )
        }
    })
    private val shared = SongListState(songs, mutableStateOf(false), mutableStateOf(null))
    @Volatile private var published: LocalSongsContent? = null
    private var refreshes = 0
    private val moreSongs = mutableListOf<String>()

    private fun showPage(maxWidth: Dp = Dp.Infinity, viewport: DpSize? = null, onSort: () -> Unit = {}) {
        compose.setContent {
            list = rememberLazyGridState()
            val host = LocalWindowInfo.current
            val deviceDensity = LocalDensity.current
            val density = if (viewport == null) deviceDensity else Density(
                minOf(host.containerSize.width / viewport.width.value, host.containerSize.height / viewport.height.value)
                    .coerceAtLeast(0.1f),
                deviceDensity.fontScale,
            )
            val window = remember(host, viewport, density) {
                if (viewport == null) host else object : WindowInfo by host {
                    override val containerSize = with(density) {
                        IntSize(viewport.width.roundToPx(), viewport.height.roundToPx())
                    }
                }
            }
            MaterialTheme {
                CompositionLocalProvider(LocalSongListState provides shared, LocalWindowInfo provides window,
                    LocalDensity provides density) {
                    Box(Modifier.widthIn(max = minOf(maxWidth, viewport?.width ?: Dp.Infinity))
                        .heightIn(max = viewport?.height ?: Dp.Infinity)) {
                        val content = rememberLocalSongsContent(songs.value, field.value, ascending = true)
                        SideEffect { published = content }
                        LocalSongsListContent(
                            content = content,
                            selection = selection,
                            listState = list, onOpenDrawer = {}, onOpenSearch = {}, onOpenSortSheet = onSort,
                            onMore = { moreSongs += it.id }, onDeleteSelection = {}, onAddToPlaylist = {},
                            pullEnabled = true, refreshing = false, onRefresh = { refreshes++ },
                        )
                    }
                }
            }
        }
        compose.awaitStable("local-song-index")
    }

    @Test
    fun wideShortWindowLocatesTheActualFileFromTheToolbarWithoutCoveringRowCommands() {
        val target = songs.value[LocalSongIndexLabels.indexOf("T") * 5]
        @Suppress("UNCHECKED_CAST")
        val playback = PlaybackController.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val previousPlayback = playback.value
        try {
            playback.value = PlayerUiState(
                current = UiTrack.fromOnline(songs.value.first().toOnlineSong()),
                localPlaybackFile = LocalPlaybackFile(target.uri, null),
            )
            showPage(viewport = DpSize(680.dp, 350.dp))
            val locate = compose.onNodeWithContentDescription("定位当前播放")
            val sort = compose.onNodeWithContentDescription("排序方式")
            val batch = compose.onNodeWithContentDescription("批量管理")
            val more = compose.onAllNodesWithContentDescription("更多")[0]
            val rail = compose.onNodeWithTag("local-song-index")
            val (locateBounds, sortBounds, batchBounds, moreBounds, railBounds) =
                compose.boundsInSameFrame(locate, sort, batch, more, rail)
            assertTrue(locateBounds.right <= sortBounds.left)
            assertEquals(locateBounds.center.y, sortBounds.center.y, 1f)
            assertEquals(locateBounds.width, sortBounds.width, 1f)
            assertTrue(sortBounds.right <= batchBounds.left)
            assertTrue(locateBounds.bottom <= moreBounds.top)
            assertTrue(moreBounds.right <= railBounds.left + 1f)
            more.performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(listOf(songs.value.first().id), moreSongs) }

            locate.performTouchInput { click(center) }
            compose.awaitStable(compose.onNodeWithText(target.title))
            batch.performClick()
            locate.assertDoesNotExist()
            compose.onNodeWithText("全选").assertIsDisplayed()
        } finally {
            playback.value = previousPlayback
        }
    }

    @Composable
    private fun LocalLibraryViewport(
        content: LocalSongsContent?,
        viewport: DpSize,
        width: Dp = viewport.width,
        height: Dp = viewport.height,
        onOpenDrawer: (() -> Unit)? = null,
    ) {
        val host = LocalWindowInfo.current
        val density = Density(minOf(host.containerSize.width / viewport.width.value, host.containerSize.height / viewport.height.value), 1f)
        val window = remember(host, viewport, density) {
            object : WindowInfo by host {
                override val containerSize = with(density) {
                    IntSize(viewport.width.roundToPx(), viewport.height.roundToPx())
                }
            }
        }
        val library = remember { SongListState(songs, mutableStateOf(true), mutableStateOf(null)) }
        MaterialTheme {
            CompositionLocalProvider(
                LocalSongListState provides library,
                LocalWindowInfo provides window,
                LocalDensity provides density,
            ) {
                Box(Modifier.size(width, height)) {
                    LocalSongsPage(content = content, deletion = rememberLocalSongDeletion(), onOpenDrawer = onOpenDrawer)
                }
            }
        }
    }

    @Test
    fun wideGridKeepsTheSearchAndSelectionWhenTheContentPaneNarrows() {
        val ready = sortLocalSongs(songs.value, LocalSortField.FileName, ascending = true)
        val shown = mutableStateOf<LocalSongsContent?>(null)
        val width = mutableStateOf(1040.dp)
        val height = mutableStateOf(640.dp)
        compose.setContent {
            LocalLibraryViewport(shown.value, DpSize(1040.dp, 640.dp), width.value, height.value)
        }

        val input = compose.onNode(hasSetTextAction())
        val panel = compose.onNodeWithTag("local-song-panel")
        val toolbar = compose.onNodeWithTag("local-song-toolbar")
        val header = compose.onNodeWithTag("local-song-title")
        val grid = compose.onNodeWithTag("local-song-grid")
        val playAll = compose.onNodeWithText("播放全部")
        compose.awaitStable(input)
        playAll.assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("还没有本地歌曲").assertDoesNotExist()
        val loading = compose.boundsInSameFrame(panel, toolbar, grid)
        val (searchBounds, playBounds, headerBounds) = compose.boundsInSameFrame(input, playAll, header)
        val (panelBounds, toolbarBounds, gridBounds) = loading
        assertTrue(panelBounds.top <= toolbarBounds.top)
        assertTrue(toolbarBounds.bottom <= gridBounds.top + 1f)
        assertTrue(gridBounds.bottom <= panelBounds.bottom + 1f)
        assertTrue(searchBounds.top >= headerBounds.top && searchBounds.bottom <= headerBounds.bottom)
        assertTrue(headerBounds.bottom <= panelBounds.top)
        assertTrue(playBounds.top >= toolbarBounds.top && playBounds.bottom <= toolbarBounds.bottom)

        compose.runOnIdle { shown.value = LocalSongsContent() }
        compose.awaitStable(compose.onNodeWithText("还没有本地歌曲"))
        playAll.assertIsNotEnabled()
        assertEquals(loading, compose.boundsInSameFrame(panel, toolbar, grid))
        val pixels = panel.captureToImage().toPixelMap()
        val cardColor = MeloraAppearance.card.toArgb()
        assertEquals(cardColor, pixels[pixels.width / 2, 8].toArgb())
        assertEquals(cardColor, pixels[pixels.width / 2, pixels.height - 24].toArgb())

        compose.runOnIdle { shown.value = ready }
        compose.awaitStable(playAll)
        playAll.assertIsEnabled()
        assertEquals(loading, compose.boundsInSameFrame(panel, toolbar, grid))
        val enabledPlayBounds = compose.boundsInSameFrame(playAll).single()
        assertEquals(playBounds.width, enabledPlayBounds.width, 1f)
        assertEquals(playBounds.height, enabledPlayBounds.height, 1f)
        val first = compose.onNodeWithText(ready.songs[0].title)
        val second = compose.onNodeWithText(ready.songs[1].title)
        val (left, right) = compose.boundsInSameFrame(first, second)
        assertEquals(left.center.y, right.center.y, 1f)
        assertTrue(left.right <= right.left)

        val section = compose.onNodeWithContentDescription("跳转到 #")
        val indexed = compose.onNodeWithText(ready.songs[ready.sections.getValue("#")].title)
        section.performClick()
        compose.awaitStable(indexed)
        section.assertIsSelected()

        val query = "z SONG 2"
        val result = compose.onNodeWithText("Z song 2")
        input.performTextInput(query)
        compose.awaitStable(result)
        compose.onNodeWithTag("local-song-index").assertDoesNotExist()
        compose.onNodeWithContentDescription("清空").performClick()
        compose.awaitStable(indexed)

        input.performTextInput(query)
        compose.awaitStable(result)
        compose.onNodeWithContentDescription("批量管理").performClick()
        input.assertIsNotFocused()
        result.performClick()
        compose.onNodeWithText("已选中 1 项").assertIsDisplayed()
        // 键盘压低可用高度时仍停留在就地搜索，等内容宽度变化再切换布局。
        compose.runOnIdle { height.value = 260.dp }
        compose.awaitStable(compose.onNodeWithContentDescription("搜索本地歌曲"))
        input.assertTextContains(query)
        compose.runOnIdle {
            height.value = 640.dp
            width.value = 390.dp
        }
        compose.awaitStable(compose.onNodeWithContentDescription("在 ${ready.songs.size} 首歌曲中搜索"))
        input.assertTextContains(query)
        result.assertIsDisplayed()
        compose.onNodeWithText("已选中 1 项").assertIsDisplayed()
        panel.assertDoesNotExist()
    }

    @Test
    fun portraitTabletUsesOneColumnAndKeepsSearchAboveTheLibraryControls() {
        val ready = sortLocalSongs(songs.value, LocalSortField.FileName, ascending = true)
        val width = mutableStateOf(800.dp)
        compose.setContent {
            LocalLibraryViewport(ready, DpSize(800.dp, 1180.dp), width = width.value, onOpenDrawer = {})
        }

        val first = compose.onNodeWithText(ready.songs[0].title, useUnmergedTree = true)
        val second = compose.onNodeWithText(ready.songs[1].title, useUnmergedTree = true)
        val input = compose.onNode(hasSetTextAction())
        val play = compose.onNodeWithText("播放全部")
        compose.awaitStable(second)
        val (above, below, search, playAll) = compose.boundsInSameFrame(first, second, input, play)
        assertTrue(above.bottom < below.top)
        assertEquals(above.left, below.left, 1f)
        assertTrue(search.bottom <= playAll.top)

        val times = compose.onAllNodesWithText("02:00", useUnmergedTree = true)
        val (firstTime, secondTime) = compose.boundsInSameFrame(times[0], times[1])
        assertTrue(firstTime.bottom < secondTime.top)
        assertEquals(firstTime.right, secondTime.right, 1f)
        compose.onAllNodesWithContentDescription("收藏到我的列表")[0].assertIsDisplayed()
        compose.onAllNodesWithContentDescription("下一首播放")[0].assertIsDisplayed()
        compose.onAllNodesWithContentDescription("更多")[0].assertIsDisplayed()

        compose.runOnIdle { width.value = 700.dp }
        compose.awaitStable(second)
        val (narrowAbove, narrowBelow) = compose.boundsInSameFrame(first, second)
        assertTrue(narrowAbove.bottom < narrowBelow.top)
        assertEquals(narrowAbove.left, narrowBelow.left, 1f)
        compose.onNodeWithTag("local-song-panel").assertIsDisplayed()
        input.assertIsDisplayed()
        compose.onNodeWithContentDescription("排序方式").assertIsDisplayed()
        compose.onNodeWithContentDescription("定位当前播放").assertIsDisplayed()
        compose.onNodeWithContentDescription("批量管理").performClick()
        compose.onNodeWithText("全选").assertIsDisplayed()
        compose.onNodeWithText("已选中 0 项").assertIsDisplayed()
        compose.onNodeWithText("取消").assertIsDisplayed()
        input.assertIsDisplayed()
    }

    @Test
    fun compactSearchBackLeavesBatchBeforeClearingTheQuery() {
        val ready = sortLocalSongs(songs.value, LocalSortField.FileName, ascending = true)
        lateinit var dispatcher: OnBackPressedDispatcher
        compose.setContent {
            val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
            SideEffect { dispatcher = owner.onBackPressedDispatcher }
            LocalLibraryViewport(ready, DpSize(360.dp, 680.dp), onOpenDrawer = {})
        }
        val search = compose.onNodeWithContentDescription("搜索本地歌曲")
        compose.awaitStable(search)
        search.performClick()
        val input = compose.onNode(hasSetTextAction())
        compose.awaitStable(input)
        val query = "z SONG 2"
        input.performTextInput(query)
        val result = compose.onNodeWithText("Z song 2")
        val batch = compose.onNodeWithContentDescription("批量管理")
        compose.awaitStable(batch)
        batch.performClick()
        compose.awaitStable(compose.onNodeWithText("已选中 0 项"))
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.awaitStable(batch)
        input.assertTextContains(query)
        result.assertIsDisplayed()
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.awaitStable(search)
        input.assertDoesNotExist()
    }

    @Test
    fun phoneLandscapeSearchSharesTheToolbarWithSortAndStillOpensSearch() {
        val ready = sortLocalSongs(songs.value, LocalSortField.FileName, ascending = true)
        compose.setContent {
            LocalLibraryViewport(ready, DpSize(680.dp, 350.dp), onOpenDrawer = {})
        }

        val search = compose.onNodeWithContentDescription("搜索本地歌曲")
        val sort = compose.onNodeWithContentDescription("排序方式")
        compose.awaitStable(search)
        val (searchBounds, sortBounds) = compose.boundsInSameFrame(search, sort)
        assertEquals(searchBounds.center.y, sortBounds.center.y, 1f)
        assertEquals(searchBounds.width, sortBounds.width, 1f)
        assertTrue(searchBounds.right <= sortBounds.left)

        search.performClick()
        compose.awaitStable(compose.onNode(hasSetTextAction()))
        compose.onNodeWithContentDescription("在 ${ready.songs.size} 首歌曲中搜索").assertIsDisplayed()
    }

    private fun showDeletionPage(targets: List<LocalSong>) {
        compose.setContent {
            val window = object : WindowInfo by LocalWindowInfo.current { override val containerSize = IntSize(800, 620) }
            MaterialTheme {
                CompositionLocalProvider(
                    LocalSongListState provides shared, LocalWindowInfo provides window, LocalDensity provides Density(1f),
                ) {
                    Box(Modifier.widthIn(max = 800.dp).heightIn(max = 620.dp)) {
                        val content = rememberLocalSongsContent(targets, field.value, ascending = true)
                        LocalSongsPage(content = content, deletion = rememberLocalSongDeletion(), onOpenDrawer = {})
                    }
                }
            }
        }
    }

    @Test fun batchDeleteCountsDistinctFilesAndKeepsSelectionOnCancel() {
        showDeletionPage(songs.value.take(2))
        val batch = compose.onNodeWithContentDescription("批量管理")
        compose.awaitStable(batch)
        batch.performClick()
        compose.awaitStable(compose.onNodeWithText("全选"))
        compose.onNodeWithText("全选").performClick()
        compose.onNodeWithText("永久删除").performClick()
        val warning = compose.onNodeWithText(context.resources.getQuantityString(R.plurals.audio_delete_batch, 2, 2))
        compose.awaitStable(warning)
        compose.onNode(hasText(context.getString(R.string.audio_delete_cancel)) and hasAnyAncestor(isDialog())).performClick()
        compose.awaitStable(compose.onNodeWithText("永久删除"))
        warning.assertDoesNotExist()
        compose.onNodeWithText("已选中 2 项").assertIsDisplayed()
        compose.onNodeWithText("永久删除").assertIsEnabled()
    }

    @Test
    fun tabletDeleteMenuStillRequiresConfirmationAndCanBeCancelled() {
        val target = songs.value.first()
        showDeletionPage(listOf(target))
        val more = compose.onNodeWithContentDescription("更多")
        compose.awaitStable(more)
        more.performClick()
        val delete = compose.onNodeWithText("永久删除")
        compose.awaitStable(delete)
        delete.performClick()
        val warning = compose.onNodeWithText(context.getString(R.string.audio_delete_song, target.title))
        compose.awaitStable(warning)
        compose.onNode(hasText(context.getString(R.string.audio_delete_cancel)) and hasAnyAncestor(isDialog())).performClick()
        compose.awaitStable(more)
        warning.assertDoesNotExist()
        compose.onNodeWithText(target.title).assertIsDisplayed()
    }

    @Test
    fun playingRowFollowsTheActualLocalUriEvenWhenOnlineUidStaysTheSame() {
        val first = songs.value.first()
        val second = first.copy(id = "another-copy", uri = "file:///nonexistent/another-copy.mp3")
        val candidates = listOf(first, second)
        val track = UiTrack.fromOnline(OnlineSong(JSONObject()
            .put("source", "kw").put("songmid", "local-highlight-fixture")
            .put("name", first.title).put("singer", first.artist).put("interval", "02:00")))
        @Suppress("UNCHECKED_CAST")
        val playback = PlaybackController.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val indexContext = LocalMediaStore.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
        val previousContext = indexContext.get(LocalMediaStore)
        val previousSongs = LocalMediaStore.songs.value
        val previousPlayback = playback.value
        try {
            indexContext.set(LocalMediaStore, null)
            LocalMediaStore.replaceAll(candidates)
            playback.value = PlayerUiState(current = track,
                localPlaybackFile = LocalPlaybackFile("file:///nonexistent/unindexed-download.mp3", null))
            compose.setContent { MaterialTheme { Text(rememberPlayingLocalId(candidates) ?: "无本地播放行") } }
            compose.awaitStable(compose.onNodeWithText("无本地播放行"))

            compose.runOnIdle { playback.value = playback.value.copy(localPlaybackFile = LocalPlaybackFile(first.uri, first)) }
            compose.awaitStable(compose.onNodeWithText(first.id))
            compose.runOnIdle { playback.value = playback.value.copy(localPlaybackFile = LocalPlaybackFile(second.uri, second)) }
            compose.awaitStable(compose.onNodeWithText(second.id))
        } finally {
            playback.value = previousPlayback
            LocalMediaStore.replaceAll(previousSongs)
            indexContext.set(LocalMediaStore, previousContext)
        }
    }

    @Test
    fun compactHeaderSeparatesSortAndBatchTouchTargets() {
        var sortOpens = 0
        showPage(300.dp) { sortOpens++ }
        val sort = compose.onNodeWithContentDescription("排序方式")
        val batch = compose.onNodeWithContentDescription("批量管理")
        val (left, right, search) = compose.boundsInSameFrame(
            sort, batch, compose.onNodeWithContentDescription("搜索本地歌曲"),
        )
        assertTrue(left.right <= right.left)
        assertEquals(left.center.y, right.center.y, 1f)
        assertEquals(search.center.x, right.center.x, 1f)
        assertEquals(left.width, right.width, 1f)
        assertTrue(left.width >= with(compose.density) { 48.dp.roundToPx() } - 1)
        sort.performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(1, sortOpens)
            assertTrue(!selection.active)
        }
        batch.performTouchInput { click(center) }
        compose.onNodeWithText("全选").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, sortOpens)
            assertTrue(selection.active)
        }
    }

    @Test
    fun changingSortDirectionKeepsTheToolbarTargetsInPlace() {
        val previous = MeloraSettings.localSortAscending.value
        try {
            MeloraSettings.localSortAscending.value = true
            showPage(300.dp)
            val sort = compose.onNodeWithContentDescription("排序方式")
            val batch = compose.onNodeWithContentDescription("批量管理")
            val before = compose.boundsInSameFrame(sort, batch)
            for (ascending in listOf(true, false, true)) {
                compose.runOnIdle { MeloraSettings.localSortAscending.value = ascending }
                val label = if (ascending) "升序" else "降序"
                assertEquals(if (ascending) "Melora.SortUpAZ" else "Melora.SortDownAZ", MeloraIcons.sortAZ(ascending).name)
                compose.awaitStable(compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label)))
                assertEquals(before, compose.boundsInSameFrame(sort, batch))
            }
        } finally {
            MeloraSettings.localSortAscending.value = previous
        }
    }

    @Test
    fun indexJumpsToActualListPositionAndKeepsBatchSelection() {
        selection.start()
        selection.toggle("local:kept")
        showPage()
        for (label in listOf("M", "A", "T", "0", "#")) {
            val expected = LocalSongIndexLabels.indexOf(label) * 5
            compose.onNodeWithContentDescription("跳转到 $label").performClick()
            // requestScrollToItem 在下一次测量生效，不把主线程空闲等同于测量已完成。
            compose.waitUntil(5_000) { list.layoutInfo.visibleItemsInfo.any { it.index == expected } }
            compose.runOnIdle {
                assertTrue("$label 首项应可见", list.layoutInfo.visibleItemsInfo.any { it.index == expected })
                assertEquals(setOf("local:kept"), selection.selectedUids)
                assertTrue(selection.active)
            }
        }
    }

    @Test
    fun indexGestureDoesNotTriggerPullRefreshAndFinishesAtLastSection() {
        showPage()
        val ready = requireNotNull(published)
        val lastSection = ready.sections.getValue("Z")
        compose.onNodeWithTag("local-song-index").performTouchInput {
            val halfCell = height / (2f * LocalSongIndexLabels.size)
            swipe(Offset(centerX, halfCell), Offset(centerX, height - halfCell), durationMillis = 650)
        }
        // requestScrollToItem 在测量时执行，触摸完成后等待目标首行真正出现。
        compose.awaitStable(compose.onNodeWithText(ready.songs[lastSection].title))
        compose.runOnIdle {
            assertEquals(0, refreshes)
            assertTrue("Z 首项应可见", list.layoutInfo.visibleItemsInfo.any { it.index == lastSection })
        }
        compose.onNodeWithTag("local-song-index-preview").assertDoesNotExist()
    }

    @Test
    fun moreButtonKeepsItsPositionAndReceivesTouchesBesideTheRail() {
        showPage(viewport = DpSize(400.dp, 800.dp))
        val more = compose.onAllNodesWithContentDescription("更多")[3]
        val rail = compose.onNodeWithTag("local-song-index")
        val (locate, batch, button, index) = compose.boundsInSameFrame(
            compose.onNodeWithContentDescription("定位当前播放"),
            compose.onNodeWithContentDescription("批量管理"), more, rail,
        )
        // 按压波纹由整颗 IconButton 绘制，单独移动图形不能满足对齐要求。
        assertEquals(batch.center.x, button.center.x, 1.5f)
        assertEquals(locate.center.x, button.center.x, 1.5f)
        assertTrue(button.center.x < index.left)
        more.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, moreSongs.size) }

        // 按在圆形反馈与索引交叠处，应跳转分组，不触发更多。
        val overlap = minOf(button.right, index.right) - index.left
        assertTrue(overlap > 0f && button.center.y in index.top..index.bottom)
        rail.performTouchInput { click(Offset(overlap / 2, button.center.y - index.top)) }
        compose.waitUntil(5_000) { list.firstVisibleItemIndex > 0 }
        compose.runOnIdle { assertEquals(1, moreSongs.size) }
        // 非字母排序时索引消失，但操作列不能左右跳动。
        compose.runOnIdle { field.value = LocalSortField.Size }
        val withoutRail = compose.onAllNodesWithContentDescription("更多")[3]
        assertEquals(button.center.x, compose.awaitStable(withoutRail).center.x, 0.5f)
        withoutRail.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(2, moreSongs.size) }
    }

    @Test
    fun nonAlphabeticalSortAndEmptyLibraryHaveNoMisleadingRail() {
        showPage()

        val sizeContent = sortLocalSongs(songs.value, LocalSortField.Size, true)
        compose.runOnIdle { field.value = LocalSortField.Size }
        compose.waitUntil(5_000) { published == sizeContent }
        compose.onNodeWithTag("local-song-index").assertDoesNotExist()

        val artistContent = sortLocalSongs(songs.value, LocalSortField.Artist, true)
        compose.runOnIdle { field.value = LocalSortField.Artist }
        // Size 的空索引快照先确认提交，因此旧的文件名快照不能提前满足此条件。
        compose.waitUntil(5_000) { published == artistContent }
        compose.awaitStable("local-song-index")

        compose.runOnIdle { songs.value = emptyList() }
        compose.waitUntil(5_000) { published == LocalSongsContent() }
        compose.onNodeWithTag("local-song-index").assertDoesNotExist()
        compose.awaitStable(compose.onNodeWithText("还没有本地歌曲"))
    }
    @Test
    fun firstCompositionAfterEveryNavigationKeepsTheSameCompleteSnapshot() {
        val tab = mutableStateOf(5)
        val entries = mutableListOf<LocalSongsContent?>()
        compose.setContent {
            val content = rememberLocalSongsContent(songs.value, field.value, true)
            SideEffect { published = content }
            MaterialTheme {
                CompositionLocalProvider(LocalSongListState provides shared) {
                    key(tab.value) {
                        if (tab.value == 5) {
                            SideEffect { entries += content }
                            LocalSongsPage(content = content, deletion = rememberLocalSongDeletion(), onOpenDrawer = {})
                        }
                    }
                }
            }
        }
        compose.waitUntil(5_000) { published != null }
        val ready = published!!
        assertEquals(sortLocalSongs(songs.value, field.value, true), ready)
        val firstSong = compose.onNodeWithText(ready.songs.first().title)
        compose.awaitStable(firstSong)
        for (otherTab in listOf(6, 2, 1)) {
            compose.runOnIdle { tab.value = otherTab }
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("搜索本地歌曲").fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle { entries.clear(); tab.value = 5 }
            // SideEffect 捕获首个快照，等待布局不会掩盖空快照或重新排序。
            compose.awaitStable(firstSong)
            compose.runOnIdle {
                assertTrue(entries.isNotEmpty())
                entries.forEach { assertSame("重入第一帧不能重新发布空列表", ready, it) }
            }
        }
    }

    @Test
    fun sortUpdatesKeepCompleteRowsAndLatestResultWinsEvenWhilePageIsAbsent() {
        val ascending = mutableStateOf(true)
        val frames = mutableListOf<LocalSongsContent?>()
        compose.setContent {
            val content = rememberLocalSongsContent(songs.value, field.value, ascending.value)
            SideEffect { published = content; frames += content }
        }
        compose.waitUntil(5_000) { published != null }
        val byTitle = requireNotNull(published)
        val byArtist = sortLocalSongs(songs.value, LocalSortField.Artist, true)
        compose.runOnIdle { frames.clear(); field.value = LocalSortField.Artist }
        compose.runOnIdle { ascending.value = false; field.value = LocalSortField.Size }
        val expected = sortLocalSongs(songs.value, LocalSortField.Size, false)
        compose.waitUntil(5_000) { published == expected }
        compose.runOnIdle {
            assertTrue(frames.isNotEmpty())
            assertTrue("更新不能丢行或先画空列表", frames.all { it?.songs?.size == songs.value.size })
            assertTrue(frames.all { it == byTitle || it == byArtist || it == expected })
        }
    }

    @Test
    fun clearingAndRepopulatingNeverResurrectsTheOldLibrary() {
        val frames = mutableListOf<LocalSongsContent?>()
        compose.setContent {
            val content = rememberLocalSongsContent(songs.value, field.value, true)
            SideEffect { published = content; frames += content }
        }
        compose.waitUntil(5_000) { published != null }
        val replacement = songs.value.takeLast(2)
        compose.runOnIdle { frames.clear(); songs.value = emptyList() }
        compose.runOnIdle {
            assertTrue(frames.isNotEmpty())
            assertTrue(frames.all { it?.songs?.isEmpty() == true && it.sections.isEmpty() })
            frames.clear()
            songs.value = replacement
        }
        compose.waitUntil(5_000) { published?.songs?.size == replacement.size }
        compose.runOnIdle {
            assertTrue(frames.all { it == null || it.songs == replacement })
            assertEquals(mapOf("Z" to 0), published!!.sections)
        }
    }

    @Test
    fun preparingSortDoesNotPretendLibraryIsEmptyAndBatchUsesDisplayedSnapshot() {
        val content = mutableStateOf<LocalSongsContent?>(null)
        var deleted = emptyList<LocalSong>()
        val known = songs.value.take(2)
        compose.setContent {
            list = rememberLazyGridState()
            MaterialTheme {
                CompositionLocalProvider(LocalSongListState provides shared) {
                    LocalSongsListContent(
                        content = content.value, selection = selection,
                        listState = list, onOpenDrawer = {}, onOpenSearch = {}, onOpenSortSheet = {},
                        onMore = {}, onDeleteSelection = { deleted = it }, onAddToPlaylist = {},
                        pullEnabled = true, refreshing = false, onRefresh = {},
                    )
                }
            }
        }
        compose.onNodeWithText("还没有本地歌曲").assertDoesNotExist()
        compose.onNodeWithTag("local-song-index").assertDoesNotExist()
        compose.runOnIdle { content.value = LocalSongsContent(known, mapOf("0" to 0)) }
        compose.onNodeWithText(known.first().title).assertIsDisplayed()
        compose.runOnIdle { selection.start() }
        compose.awaitStable(compose.onNodeWithText("全选"))
        compose.onNodeWithText("全选").performClick()
        compose.runOnIdle { assertEquals(known.map { it.localUid() }.toSet(), selection.selectedUids) }
        compose.awaitStable(compose.onNodeWithText("永久删除"))
        compose.onNodeWithText("永久删除").performClick()
        compose.runOnIdle { assertEquals(known, deleted) }
    }
}
