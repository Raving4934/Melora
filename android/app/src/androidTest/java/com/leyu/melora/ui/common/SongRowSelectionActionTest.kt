package com.leyu.melora.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Density
import com.leyu.melora.playback.AudioQualityBadge
import com.leyu.melora.playback.AudioQualityTier
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.CachedSongIndex
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.local.LocalSongRow
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.theme.MeloraAppearance
import org.json.JSONObject
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SongRowSelectionActionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun completeCacheAndSavedFilesShareOneStableBadge() {
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "cached").put("name", "歌曲")
            .put("singer", "测试歌手").put("_types", JSONObject().put("flac", JSONObject())))
        val cached = mutableStateOf<Map<String, CachedSongIndex.Entry>>(emptyMap())
        val saved = mutableStateOf<Map<String, AudioSpecification?>>(emptyMap())
        val shared = SongListState(mutableStateOf(emptyList()), mutableStateOf(false), mutableStateOf(null),
            cachedSongs = cached, savedSongs = saved)
        val original = MeloraAppearance.mode
        fun badge(label: String) = compose.onNodeWithContentDescription(label, substring = true, useUnmergedTree = true)
        try {
            compose.setContent {
                CompositionLocalProvider(LocalSongListState provides shared) {
                    Box(Modifier.width(300.dp).testTag("row")) { OnlineSongRow(song, onClick = {}) }
                }
            }
            val bounds = compose.onNodeWithTag("row").fetchSemanticsNode().boundsInRoot
            for ((dark, ink) in listOf(false to false, true to false, false to true)) {
                compose.runOnIdle {
                    MeloraAppearance.isDark = dark
                    MeloraAppearance.isEInk = ink
                    cached.value = mapOf(song.uid to CachedSongIndex.Entry(song.uid, AudioQualityBadge(AudioQualityTier.High), 2))
                }
                val cachedBounds = badge("缓存").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                badge("HQ").assertIsDisplayed()
                badge("LOSSLESS").assertDoesNotExist()
                compose.runOnIdle { saved.value = mapOf(song.uid to null) }
                badge("缓存").assertDoesNotExist()
                badge("HQ").assertDoesNotExist()
                assertEquals(cachedBounds, badge("本地").assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
                compose.runOnIdle { saved.value = emptyMap(); cached.value = emptyMap() }
                badge("缓存").assertDoesNotExist()
                badge("本地").assertDoesNotExist()
                badge("LOSSLESS").assertIsDisplayed()
                assertEquals(bounds, compose.onNodeWithTag("row").fetchSemanticsNode().boundsInRoot)
            }
        } finally {
            compose.runOnIdle { MeloraAppearance.mode = original }
        }
    }

    @Test fun selectionOnlyAnimatesChangesAndReversesFromTheCurrentValue() {
        val selected = mutableStateOf(true)
        var progress: State<Float>? = null
        compose.setContent {
            val transition = selectionTransition(selected.value, durationMillis = 180)
            SideEffect { progress = transition }
        }
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle {
                assertNull(progress)
                selected.value = false
            }
            compose.mainClock.advanceTimeBy(96)
            val middle = compose.runOnIdle { requireNotNull(progress).value }
            assertTrue(middle > 0f && middle < 1f)
            compose.runOnIdle { selected.value = true }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle {
                val reversal = requireNotNull(progress).value
                assertTrue(reversal > 0f && reversal < 1f)
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.runOnIdle { assertNull(progress) }
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun wideSongsSeparateTheAlbumAndChaptersKeepTheirOwnMenu() {
        val raw = JSONObject().put("source", "kw").put("songmid", "wide-row").put("interval", "04:31")
            .put("name", "歌曲").put("singer", "歌手").put("albumName", "首张专辑")
        val song = OnlineSong(raw)
        val chapter = OnlineSong(JSONObject(raw.toString()).put("isBookChapter", true))
        val width = mutableStateOf(940.dp)
        val item = mutableStateOf(song)
        var menuOpened = false
        compose.setContent {
            val window = object : WindowInfo by LocalWindowInfo.current { override val containerSize = IntSize(550, 420) }
            CompositionLocalProvider(LocalDensity provides Density(0.5f), LocalWindowInfo provides window) {
                MeloraTheme {
                    SongListStateProvider {
                        Box(Modifier.width(width.value)) {
                            OnlineSongRow(item.value, showAlbum = true, onClick = {}, onMore = { menuOpened = true })
                        }
                    }
                }
            }
        }
        compose.awaitStable(compose.onNodeWithText("首张专辑"))
        compose.onNodeWithText("歌手").assertIsDisplayed()
        compose.onNodeWithContentDescription("下一首播放").assertIsDisplayed()
        compose.runOnIdle { width.value = 490.dp }
        compose.onNodeWithText("歌手 · 首张专辑").assertIsDisplayed()
        compose.runOnIdle { item.value = chapter }
        compose.onNodeWithText("04:31").assertIsDisplayed()
        compose.onNodeWithContentDescription("下一首播放").assertDoesNotExist()
        compose.onNodeWithContentDescription("更多").performClick()
        assertEquals(true, menuOpened)
    }

    @Test fun songCommandsFollowTheActualPaneAndOnlyOpenTheRequestedPicker() {
        val width = mutableStateOf(560.dp)
        val fontScale = mutableStateOf(1f)
        val selection = mutableStateOf(false)
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "row-actions")
            .put("interval", "04:31").put("name", "很长的歌曲标题".repeat(6)).put("singer", "测试歌手").put("img", "file:///fixture.jpg"))
        var played = 0
        var more = 0
        var removed = 0
        compose.setContent {
            val window = object : WindowInfo by LocalWindowInfo.current { override val containerSize = IntSize(900, 640) }
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale.value), LocalWindowInfo provides window) {
                MeloraTheme {
                    SongListStateProvider {
                        Box(Modifier.width(width.value)) {
                            OnlineSongRow(song, onMore = { more++ }, onClick = { played++ },
                                selectionMode = selection.value, onRemoveFromPlaylist = { removed++ })
                        }
                    }
                }
            }
        }
        fun action(label: String) = compose.onNodeWithContentDescription(label)
        val rowHeight = compose.awaitStable(compose.onNodeWithText(song.name)).height
        for (label in listOf("收藏到我的列表", "下一首播放", "更多")) {
            action(label).assertIsDisplayed().assertHasClickAction()
        }
        compose.onNodeWithText("04:31").assertIsDisplayed()
        action("从歌单移除").assertDoesNotExist()
        action("更多").performClick()
        compose.awaitStable(compose.onNodeWithText("从歌单移除"))
        compose.onNodeWithText("下载音频").assertIsDisplayed()
        compose.onNodeWithText("下一首播放").assertDoesNotExist()
        compose.onNodeWithText("从歌单移除").performTouchInput { click() }
        assertEquals(1, removed)
        compose.runOnIdle { selection.value = true }
        action("下一首播放").assertDoesNotExist()
        action("选择歌曲").assertIsDisplayed()
        action("更多").assertDoesNotExist()
        action("收藏到我的列表").assertDoesNotExist()
        compose.onNodeWithText("04:31").assertDoesNotExist()
        compose.runOnIdle {
            selection.value = false
            width.value = 352.dp
        }
        action("下载音频").assertDoesNotExist()
        action("更多").performClick()
        assertEquals(1, more)
        assertEquals(rowHeight, compose.onNodeWithText(song.name).fetchSemanticsNode().boundsInRoot.height, 1f)
        compose.runOnIdle {
            width.value = 560.dp
            fontScale.value = 1.4f
        }
        // 无论是否显示封面，先让出时长列，再在更大字号下收起快捷操作。
        action("下一首播放").assertIsDisplayed()
        compose.onNodeWithText("04:31").assertDoesNotExist()
        compose.runOnIdle { fontScale.value = 1.8f }
        action("更多").assertIsDisplayed()
        action("下一首播放").assertDoesNotExist()
        compose.onNodeWithText("04:31").assertDoesNotExist()
        compose.runOnIdle { fontScale.value = 1f }
        action("更多").performTouchInput { click() }
        compose.awaitStable(compose.onNodeWithText("添加到歌单"))
        compose.onNodeWithText("添加到歌单").performClick()
        compose.awaitStable(compose.onNodeWithText("添加到歌单"))
        compose.onNodeWithText("下一首播放").assertDoesNotExist()
        assertEquals(0, played)
        assertEquals(1, more)
    }

    @Test fun localCommandsUseExactFileForUpgradeAndDeletionWithoutPlaying() {
        val file = LocalSong(id = "row-local", uri = "file:///fixture.mp3", title = "本地测试", artist = "歌手",
            album = "", durationMs = 120_000, sizeBytes = 1000, mimeType = "audio/mpeg",
            sampleRate = 44100, bitrate = 128000, modifiedAt = 1, addedAt = 1, folder = "music")
        val shared = SongListState(mutableStateOf(listOf(file)), mutableStateOf(false), mutableStateOf(null),
            favorites = mutableStateOf(setOf(file.localUid())))
        var deleted = 0
        val viewport = mutableStateOf(IntSize(900, 640))
        compose.setContent {
            val window = object : WindowInfo by LocalWindowInfo.current { override val containerSize = viewport.value }
            CompositionLocalProvider(
                LocalDensity provides Density(1f), LocalWindowInfo provides window, LocalSongListState provides shared,
            ) {
                MaterialTheme {
                    Box(Modifier.width(560.dp)) {
                        LocalSongRow(file, selectionMode = false, selected = false,
                            onClick = { error("操作不能触发播放") }, onMore = { error("不应打开更多菜单") },
                            onDelete = { deleted++ })
                    }
                }
            }
        }
        // 小横屏只保留时长和更多，展开后才有行内快捷操作。
        compose.awaitStable(compose.onNodeWithContentDescription("更多"))
        compose.onNodeWithText("02:00").assertIsDisplayed()
        compose.onNodeWithContentDescription("取消收藏").assertDoesNotExist()
        compose.onNodeWithContentDescription("下一首播放").assertDoesNotExist()
        compose.runOnIdle { viewport.value = IntSize(1000, 640) }
        compose.awaitStable(compose.onNodeWithContentDescription("取消收藏"))
        compose.onNodeWithContentDescription("下一首播放").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("02:00").assertIsDisplayed()
        compose.onNodeWithContentDescription("永久删除").assertDoesNotExist()
        compose.onNodeWithContentDescription("更多").performClick()
        compose.awaitStable(compose.onNodeWithText("下载更高音质"))
        compose.onNodeWithText("编辑歌曲信息").assertIsDisplayed()
        compose.onNodeWithText("下载更高音质").performTouchInput { click() }
        assertEquals(file, shared.downloadTarget?.second)
        assertEquals(file.localUid(), shared.downloadTarget?.first?.uid)
        compose.onNodeWithContentDescription("更多").performClick()
        compose.awaitStable(compose.onNodeWithText("永久删除"))
        compose.onNodeWithText("永久删除").performTouchInput { click() }
        assertEquals(1, deleted)
    }

    @Test fun landscapeUsesThreeActionsAndKeepsPhoneSheetAcrossResizing() {
        val size = mutableStateOf(IntSize(800, 360))
        val open = mutableStateOf(false)
        val selection = mutableStateOf(false)
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "phone-actions")
            .put("name", "横屏歌曲").put("singer", "测试歌手").put("interval", "03:17"))
        compose.setContent {
            val host = LocalWindowInfo.current
            val window = object : WindowInfo by host { override val containerSize = size.value }
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalWindowInfo provides window) {
                MeloraTheme {
                    SongListStateProvider {
                        Column(Modifier.width(size.value.width.dp)) {
                            OnlineSongRow(song, selectionMode = selection.value, isFavorite = true,
                                onMore = { open.value = true }, onClick = { error("不应触发播放") })
                        }
                        if (open.value) SongMoreSheet(song, onDismiss = { open.value = false })
                    }
                }
            }
        }
        fun action(label: String) = compose.onNodeWithContentDescription(label)
        compose.awaitStable(action("取消收藏"))
        action("下一首播放").assertIsDisplayed()
        action("下载音频").assertDoesNotExist()
        compose.onNodeWithText("03:17").assertDoesNotExist()
        action("更多").performClick()
        compose.awaitStable(compose.onNodeWithText("添加到歌单"))
        compose.onNode(isDialog()).assertExists()
        compose.runOnIdle { open.value = false; size.value = IntSize(360, 800) }
        action("下一首播放").assertDoesNotExist()
        action("更多").assertIsDisplayed()
        compose.runOnIdle { selection.value = true }
        action("选择歌曲").assertIsDisplayed()
        action("更多").assertDoesNotExist()
    }

    @Test fun selectionActionReportsCheckboxStateOnlyInBatchMode() {
        val active = mutableStateOf(true)
        val selected = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                SongRowSelectionAction(active.value, selected.value, {}, { selected.value = !selected.value })
            }
        }
        val check = compose.onNodeWithContentDescription("选择歌曲")
        check.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff().performClick().assertIsOn().performClick().assertIsOff()
        compose.runOnIdle { active.value = false }
        compose.onNodeWithContentDescription("更多").assertHasClickAction()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
    }

    @Test fun largeTextSelectionCountStaysClearOfSelectAllInNarrowHeader() {
        val songs = List(100) { OnlineSong(JSONObject().put("source", "kw").put("songmid", "$it")) }
        val selection = SongSelectionState().apply { start(); toggleAll(songs) }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                MeloraTheme {
                    Box(Modifier.width(300.dp)) {
                        SongSelectionTopBar(selection, songs) {}
                    }
                }
            }
        }
        val left = compose.onNodeWithText("取消全选", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val hit = compose.onNodeWithText("取消全选").assertHasClickAction().fetchSemanticsNode().boundsInRoot
        val count = compose.onNodeWithText("已选中 100 项").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val close = compose.onNodeWithContentDescription("退出批量管理").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("批量操作和计数不应重叠 $left $count $close", left.right < count.left && count.right < close.left)
        assertTrue("取消全选的触区不能覆盖计数 $hit $count", hit.right <= count.left)
    }

    @Test fun interruptedCrossfadeKeepsTheSlotAndNeverClicksThroughToMore() {
        val selection = mutableStateOf(false)
        var more = 0
        var toggles = 0
        compose.setContent {
            MaterialTheme {
                SongRowSelectionAction(selection.value, true, { more++ }, { toggles++ }, Modifier.testTag("action"))
            }
        }
        val slot = compose.onNodeWithTag("action", useUnmergedTree = true)
        slot.assertWidthIsEqualTo(36.dp).assertHeightIsEqualTo(36.dp)
        val bounds = slot.fetchSemanticsNode().boundsInRoot
        slot.performTouchInput { click(center) }
        assertEquals(1, more)
        compose.mainClock.autoAdvance = false
        try {
            repeat(3) {
                compose.runOnIdle { selection.value = true }
                compose.mainClock.advanceTimeBy(64)
                slot.performTouchInput { click(center) }
                assertEquals(it + 1, toggles)
                assertEquals(it + 1, more)
                compose.runOnIdle { selection.value = false }
                compose.mainClock.advanceTimeBy(32)
                slot.performTouchInput { click(center) }
                assertEquals(it + 2, more)
                assertEquals(it + 1, toggles)
                assertEquals(bounds, slot.fetchSemanticsNode().boundsInRoot)
            }
            compose.mainClock.advanceTimeBy(250)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun slotWithoutMoreKeepsItsSizeAndOnlyTogglesInSelectionMode() {
        val selection = mutableStateOf(false)
        var toggles = 0
        var rowClicks = 0
        compose.setContent {
            MaterialTheme {
                Box(Modifier.clickable { rowClicks++ }) {
                    SongRowSelectionAction(selection.value, false, null, { toggles++ }, Modifier.testTag("action"))
                }
            }
        }
        val slot = compose.onNodeWithTag("action", useUnmergedTree = true)
        slot.assertWidthIsEqualTo(36.dp).assertHeightIsEqualTo(36.dp)
        slot.performTouchInput { click(center) }
        assertEquals(0, toggles)
        assertEquals(1, rowClicks)
        compose.runOnIdle { selection.value = true }
        compose.waitForIdle()
        slot.performTouchInput { click(center) }
        assertEquals(1, toggles)
        assertEquals(1, rowClicks)
        compose.runOnIdle { selection.value = false }
        compose.waitForIdle()
        slot.assertWidthIsEqualTo(36.dp).assertHeightIsEqualTo(36.dp)
        slot.performTouchInput { click(center) }
        assertEquals(1, toggles)
        assertEquals(2, rowClicks)
    }
}
