package com.leyu.melora.ui.my

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.DownloadCenter
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.MeloraTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun downloadSectionsUseAvailableWidthAndKeepStateActions() {
        val records = DownloadCenter.records as MutableStateFlow<List<DownloadCenter.Record>>
        val priorRecords = records.value
        val downloading = record("layout-transferring", "正在传输的单曲", DownloadCenter.Status.Downloading)
        val paused = record("layout-paused", "暂停的单曲", DownloadCenter.Status.Paused)
        val failed = record("layout-failed", "待重试的单曲", DownloadCenter.Status.Failed)
        val completed = record("layout-completed", "已经下载的单曲", DownloadCenter.Status.Done)
        val landscape = DpSize(1050.dp, 710.dp)
        val viewport = mutableStateOf(landscape)
        val visible = mutableStateOf(true)
        val taskHeading = compose.onNodeWithTag("downloads-tasks")
        val completedHeading = compose.onNodeWithTag("downloads-completed")

        try {
            records.value = listOf(completed, downloading, paused, failed)
            compose.setContent {
                if (visible.value) {
                    val size = viewport.value
                    val host = LocalWindowInfo.current
                    val density = Density(
                        minOf(host.containerSize.width / size.width.value, host.containerSize.height / size.height.value),
                    )
                    val window = remember(host, size, density) {
                        object : WindowInfo by host {
                            override val containerSize = with(density) {
                                IntSize(size.width.roundToPx(), size.height.roundToPx())
                            }
                        }
                    }
                    CompositionLocalProvider(LocalWindowInfo provides window, LocalDensity provides density) {
                        Box(Modifier.size(size)) { MeloraTheme { DownloadsPage(onBack = {}) } }
                    }
                }
            }

            compose.awaitStable(completedHeading)
            val (taskColumn, completedColumn) = compose.boundsInSameFrame(taskHeading, completedHeading)
            assertEquals(taskColumn.top, completedColumn.top, 1f)
            assertTrue(completedColumn.left > taskColumn.right)
            compose.onNodeWithContentDescription("暂停下载").assertHasClickAction()
            compose.onNodeWithContentDescription("继续下载").assertHasClickAction()
            compose.onNodeWithContentDescription("重试下载").assertHasClickAction()
            compose.onNodeWithText("测试歌手 · FLAC").assertIsDisplayed()

            compose.runOnIdle { viewport.value = DpSize(800.dp, 1150.dp) }
            compose.awaitStable(completedHeading)
            val (portraitTasks, portraitCompleted) = compose.boundsInSameFrame(taskHeading, completedHeading)
            assertEquals(portraitTasks.left, portraitCompleted.left, 1f)
            assertEquals(portraitTasks.right, portraitCompleted.right, 1f)
            assertTrue(portraitCompleted.top > portraitTasks.bottom)

            compose.runOnIdle {
                viewport.value = landscape
                records.value = listOf(completed)
            }
            compose.awaitStable(completedHeading)
            taskHeading.assertDoesNotExist()
            val expanded = compose.boundsInSameFrame(completedHeading).single()
            assertEquals(taskColumn.left, expanded.left, 1f)
            assertEquals(completedColumn.right, expanded.right, 1f)
        } finally {
            compose.runOnIdle {
                visible.value = false
                records.value = priorRecords
            }
        }
    }

    private fun record(id: String, title: String, status: DownloadCenter.Status): DownloadCenter.Record {
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", id)
            .put("name", title).put("singer", "测试歌手").put("img", "file:///download-layout.png"))
        return DownloadCenter.Record(
            id = id,
            name = title,
            song = song,
            status = status,
            percent = if (status == DownloadCenter.Status.Done) 100 else 62,
            detail = when (status) {
                DownloadCenter.Status.Downloading -> "正在下载"
                DownloadCenter.Status.Paused -> "已暂停"
                DownloadCenter.Status.Failed -> "音源暂不可用，请换源重试"
                DownloadCenter.Status.Done -> "已下载"
            },
            fileName = "测试音频.flac".takeIf { status == DownloadCenter.Status.Done },
            updatedAt = 0L,
        )
    }
}
