package com.leyu.melora.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.local.LocalSongRow
import com.leyu.melora.ui.theme.MeloraTheme
import org.json.JSONObject
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SongRowSelectionActionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun songCommandsFollowTheActualPaneAndOnlyOpenTheRequestedPicker() {
        val width = mutableStateOf(560.dp)
        val fontScale = mutableStateOf(1f)
        val selection = mutableStateOf(false)
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "row-actions")
            .put("name", "很长的歌曲标题".repeat(6)).put("singer", "测试歌手").put("img", "file:///fixture.jpg"))
        var played = 0
        var more = 0
        var removed = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale.value)) {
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
        for (label in listOf("收藏到我的列表", "下一首播放", "添加到歌单", "下载音频", "从歌单移除")) {
            action(label).assertIsDisplayed().assertHasClickAction()
        }
        action("更多").assertDoesNotExist()
        action("从歌单移除").performTouchInput { click() }
        assertEquals(1, removed)
        compose.runOnIdle { selection.value = true }
        action("下一首播放").assertDoesNotExist()
        action("选择歌曲").assertIsDisplayed()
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
            fontScale.value = 1.6f
        }
        action("更多").assertIsDisplayed()
        compose.runOnIdle { fontScale.value = 1f }
        action("添加到歌单").performTouchInput { click() }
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
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalSongListState provides shared) {
                MaterialTheme {
                    Box(Modifier.width(560.dp)) {
                        LocalSongRow(file, selectionMode = false, selected = false,
                            onClick = { error("操作不能触发播放") }, onMore = { error("不应打开更多菜单") },
                            onDelete = { deleted++ })
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("取消收藏").assertIsDisplayed()
        compose.onNodeWithContentDescription("下载更高音质").performTouchInput { click() }
        assertEquals(file, shared.downloadTarget?.second)
        assertEquals(file.localUid(), shared.downloadTarget?.first?.uid)
        compose.onNodeWithContentDescription("永久删除").performTouchInput { click() }
        assertEquals(1, deleted)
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
