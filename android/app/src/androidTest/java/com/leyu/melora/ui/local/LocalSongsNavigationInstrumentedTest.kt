package com.leyu.melora.ui.local

import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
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
    private lateinit var list: LazyListState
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
            list = rememberLazyListState()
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

    @Test
    fun tabletDeleteMenuStillRequiresConfirmationAndCanBeCancelled() {
        val target = songs.value.first()
        compose.setContent {
            val window = object : WindowInfo by LocalWindowInfo.current { override val containerSize = IntSize(800, 620) }
            MaterialTheme {
                CompositionLocalProvider(
                    LocalSongListState provides shared, LocalWindowInfo provides window, LocalDensity provides Density(1f),
                ) {
                    Box(Modifier.widthIn(max = 800.dp).heightIn(max = 620.dp)) {
                        val content = rememberLocalSongsContent(listOf(target), field.value, ascending = true)
                        LocalSongsPage(content = content, deletion = rememberLocalSongDeletion(), onOpenDrawer = {})
                    }
                }
            }
        }
        val more = compose.onNodeWithContentDescription("更多")
        compose.awaitStable(more)
        more.performClick()
        val delete = compose.onNodeWithText("永久删除")
        compose.awaitStable(delete)
        delete.performClick()
        val warning = compose.onNodeWithText("将从设备中删除 1 个音频文件，且无法恢复。")
        compose.awaitStable(warning)
        compose.onNodeWithText("取消").performClick()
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
        showPage(maxWidth = 400.dp)
        val more = compose.onAllNodesWithContentDescription("更多")[3]
        val originalCenter = compose.awaitStable(more).center.x
        val rail = compose.onNodeWithTag("local-song-index").fetchSemanticsNode().boundsInRoot
        assertTrue("更多图标中心不能落入字母触摸区: center=$originalCenter rail=$rail", originalCenter < rail.left)
        more.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, moreSongs.size) }
        // 非字母排序时索引消失，但操作列不能左右跳动。
        compose.runOnIdle { field.value = LocalSortField.Size }
        val withoutRail = compose.onAllNodesWithContentDescription("更多")[3]
        assertEquals(originalCenter, withoutRail.fetchSemanticsNode().boundsInRoot.center.x, 0.5f)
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
            list = rememberLazyListState()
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
