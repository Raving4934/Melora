package com.leyu.melora.ui.my

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.DownloadCenter
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadRecordSheetTest {
    @get:Rule val compose = createComposeRule()
    private val actions = mutableListOf<String>()

    private fun show(status: DownloadCenter.Status, fileName: String? = null) {
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "sheet-song").put("name", "示例"))
        val record = DownloadCenter.Record(
            id = song.uid, name = song.name, song = song, status = status, percent = 0,
            detail = "任务详情", fileName = fileName, updatedAt = 0,
        )
        compose.setContent {
            MeloraTheme {
                DownloadRecordSheet(
                    record, onDismiss = { actions += "dismiss" }, onPlay = { actions += "play" },
                    onPause = { actions += "pause" }, onResume = { actions += "resume" },
                    onRetry = { actions += "retry" }, onDelete = { actions += "delete" },
                    onRemoveRecord = { actions += "remove" }, onAddToPlaylist = { actions += "add" },
                )
            }
        }
        compose.awaitStable(compose.onNodeWithText("任务详情"))
    }

    @Test fun removingACompletedRecordKeepsItsFile() {
        show(DownloadCenter.Status.Done, "audio.flac")
        compose.onNodeWithText("下载音频").assertDoesNotExist()
        compose.onNodeWithText("删除本地文件").assertHasClickAction()
        compose.onNodeWithText("仅移除下载记录").performScrollTo()
            .assertTextContains("保留本地音频文件", substring = true).performClick()
        compose.runOnIdle { assertEquals(listOf("remove"), actions) }
    }

    @Test fun failedDownloadWithoutAFileOnlyOffersRecordRemoval() {
        show(DownloadCenter.Status.Failed)
        compose.onNodeWithText("删除本地文件").assertDoesNotExist()
        compose.onNodeWithText("移除失败记录").assertHasClickAction()
        compose.onNodeWithText("重试下载").assertTextEquals("重试下载").performClick()
        compose.runOnIdle { assertEquals(listOf("retry"), actions) }
    }

    @Test fun pausedDownloadResumesWithoutDeletingTheTask() {
        show(DownloadCenter.Status.Paused)
        compose.onNodeWithText("删除下载任务").assertHasClickAction()
        compose.onNodeWithText("仅移除下载记录").assertDoesNotExist()
        compose.onNodeWithText("继续下载").assertTextEquals("继续下载").performClick()
        compose.runOnIdle { assertEquals(listOf("resume"), actions) }
    }
}
