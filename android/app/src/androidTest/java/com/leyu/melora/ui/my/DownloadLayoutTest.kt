package com.leyu.melora.ui.my

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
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
import java.util.concurrent.atomic.AtomicReference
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
                if (visible.value) DownloadViewport(viewport.value)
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

    @Test fun lastTaskCompletionKeepsHistoryRecordAcrossPaneCollapseAndRecreation() {
        val records = DownloadCenter.records as MutableStateFlow<List<DownloadCenter.Record>>
        val previous = records.value
        val layout = StateRestorationTester(compose)
        val landscape = DpSize(1050.dp, 710.dp)
        val viewport = mutableStateOf(landscape)
        val visible = mutableStateOf(true)
        val task = record("viewport-active", "最后一个任务", DownloadCenter.Status.Downloading)
        val history = (1..79).map { record("viewport-$it", "下载历史 $it", DownloadCenter.Status.Done) }
        val target = compose.onNodeWithText("下载历史 41")
        val lists = compose.onAllNodes(hasScrollToIndexAction())

        try {
            records.value = listOf(task) + history
            layout.setContent {
                if (visible.value) DownloadViewport(viewport.value)
            }
            compose.awaitStable(compose.onNodeWithTag("downloads-completed"))
            lists.assertCountEquals(2)
            lists[1].performScrollToIndex(41)
            val originalTop = compose.awaitStable(target).top

            compose.runOnIdle { records.value = listOf(task.copy(status = DownloadCenter.Status.Paused)) + history }
            assertEquals(originalTop, compose.awaitStable(target).top, 2f)
            compose.runOnIdle { records.value = listOf(task.copy(status = DownloadCenter.Status.Failed)) + history }
            assertEquals(originalTop, compose.awaitStable(target).top, 2f)
            lists.assertCountEquals(2)

            compose.runOnIdle { records.value = listOf(task.copy(status = DownloadCenter.Status.Done, percent = 100)) + history }
            assertEquals(originalTop, compose.awaitStable(target).top, 2f)
            lists.assertCountEquals(1)

            // 恢复过程前再插入一项，验证以媒体记录的稳定 ID 定位。
            compose.runOnIdle {
                viewport.value = DpSize(760.dp, 1050.dp)
                records.value = listOf(record("viewport-new", "新下载的曲目", DownloadCenter.Status.Done)) + records.value
            }
            compose.awaitStable(target)
            lists.assertCountEquals(1)
            layout.emulateSavedInstanceStateRestore()
            target.assertIsDisplayed()
        } finally {
            compose.runOnIdle {
                visible.value = false
                records.value = previous
            }
        }
    }

    @Test fun taskAnchorMovesToTaskPaneWhenRecreatedInAWiderWindow() {
        val narrow = DpSize(760.dp, 1050.dp)
        val wide = DpSize(1050.dp, 710.dp)
        withDownloadAnchors(narrow) { viewport, layout ->
            val lists = compose.onAllNodes(hasScrollToIndexAction())
            val target = compose.onNodeWithText("暂停任务 20")
            lists.assertCountEquals(1)
            lists[0].performScrollToIndex(20)
            compose.awaitStable(target)

            viewport.set(wide)
            layout.emulateSavedInstanceStateRestore()

            lists.assertCountEquals(2)
            target.assertIsDisplayed()
            compose.onNodeWithText("完成记录 1").assertIsDisplayed()
        }
    }

    @Test fun taskPaneLastScrolledRemainsVisibleWhenRecreatedInASingleColumn() {
        val narrow = DpSize(760.dp, 1050.dp)
        val wide = DpSize(1050.dp, 710.dp)
        withDownloadAnchors(wide) { viewport, layout ->
            val lists = compose.onAllNodes(hasScrollToIndexAction())
            val target = compose.onNodeWithText("暂停任务 20")
            val history = compose.onNodeWithText("完成记录 30")
            lists.assertCountEquals(2)
            lists[1].performScrollToIndex(30)
            compose.awaitStable(history)
            lists[0].performScrollToIndex(20)
            // 在任务栏实际滑动，确保单列沿用最近操作的窗格。
            lists[0].performTouchInput {
                swipeUp(startY = centerY, endY = centerY - height * 0.04f, durationMillis = 600)
            }
            compose.awaitStable(target)
            history.assertIsDisplayed()

            viewport.set(narrow)
            layout.emulateSavedInstanceStateRestore()

            lists.assertCountEquals(1)
            target.assertIsDisplayed()
        }
    }

    private fun withDownloadAnchors(
        initial: DpSize,
        test: (AtomicReference<DpSize>, StateRestorationTester) -> Unit,
    ) {
        val records = DownloadCenter.records as MutableStateFlow<List<DownloadCenter.Record>>
        val previous = records.value
        val visible = mutableStateOf(true)
        val viewport = AtomicReference(initial)
        val layout = StateRestorationTester(compose)
        try {
            records.value = (1..42).map { record("anchor-task-$it", "暂停任务 $it", DownloadCenter.Status.Paused) } +
                (1..64).map { record("anchor-done-$it", "完成记录 $it", DownloadCenter.Status.Done) }
            // 改尺寸不触发旧组合更新，模拟旧窗口先保存，再在新窗口首次组合。
            layout.setContent { if (visible.value) DownloadViewport(viewport.get()) }
            test(viewport, layout)
        } finally {
            compose.runOnIdle {
                visible.value = false
                records.value = previous
            }
        }
    }

    @Composable
    private fun DownloadViewport(size: DpSize) {
        val host = LocalWindowInfo.current
        val density = Density(minOf(host.containerSize.width / size.width.value, host.containerSize.height / size.height.value))
        val window = remember(host, size, density) {
            object : WindowInfo by host {
                override val containerSize = with(density) { IntSize(size.width.roundToPx(), size.height.roundToPx()) }
            }
        }
        CompositionLocalProvider(LocalWindowInfo provides window, LocalDensity provides density) {
            Box(Modifier.size(size)) { MeloraTheme { DownloadsPage(onBack = {}) } }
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
