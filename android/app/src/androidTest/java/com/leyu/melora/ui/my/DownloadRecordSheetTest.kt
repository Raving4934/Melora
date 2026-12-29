package com.leyu.melora.ui.my

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.DownloadCenter
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.downloadFailureDiagnostic
import com.leyu.melora.playback.downloadFailureMessage
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadRecordSheetTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val actions = mutableListOf<String>()
    private val current = mutableStateOf<DownloadCenter.Record?>(null)
    private val dnsFailure =
        "java.io.IOException: java.util.concurrent.ExecutionException: java.net.UnknownHostException: " +
            "Unable to resolve host \"audio.example.invalid\": No address associated with hostname"

    private fun show(
        status: DownloadCenter.Status,
        fileName: String? = null,
        detail: String = "任务详情",
        fontScale: Float = 1f,
        audioSpec: AudioSpecification? = null,
        sourceQuality: String? = null,
    ) {
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "sheet-song").put("name", "示例"))
        current.value = DownloadCenter.Record(
            id = song.uid, name = song.name, song = song, status = status, percent = 0,
            detail = detail, fileName = fileName, updatedAt = 0,
            audioSpec = audioSpec, sourceQuality = sourceQuality,
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MeloraTheme {
                    DownloadRecordSheet(
                        checkNotNull(current.value), onDismiss = { actions += "dismiss" }, onPlay = { actions += "play" },
                        onPause = { actions += "pause" }, onResume = { actions += "resume" },
                        onRetry = { actions += "retry" }, onDelete = { actions += "delete" },
                        onRemoveRecord = { actions += "remove" }, onAddToPlaylist = { actions += "add" },
                    )
                }
            }
        }
        compose.awaitStable(compose.onNodeWithText("示例"))
    }

    private fun requestFileDeletion() {
        compose.onNodeWithText(context.getString(R.string.audio_delete_action)).performScrollTo().performClick()
        compose.awaitStable(compose.onNodeWithText(context.getString(R.string.audio_delete_title)))
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
    }

    @Test fun completedDownloadShowsPlaybackWithoutRepeatingTheFilename() {
        val fileName = "示例 - 歌手.flac"
        val detail = "已下载（实际音质 flac24bit）"
        show(DownloadCenter.Status.Done, fileName, detail)
        acrossThemes {
            compose.onNodeWithText("示例").assertIsDisplayed()
            compose.onNodeWithText(detail).assertIsDisplayed()
            compose.onNodeWithText(fileName, substring = true).assertDoesNotExist()
            compose.onNodeWithText("立即播放").assertIsDisplayed().assertHasClickAction()
        }
        compose.onNodeWithText("立即播放").performClick()
        compose.runOnIdle { assertEquals(listOf("play"), actions) }
    }

    @Test fun completedFileRequiresExplicitConfirmationAndCanBeCancelled() {
        show(DownloadCenter.Status.Done, "audio.flac")
        requestFileDeletion()
        acrossThemes {
            compose.onNodeWithText(context.getString(R.string.audio_delete_download, "audio.flac")).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.audio_delete_confirm)).assertHasClickAction()
        }
        compose.onNodeWithText(context.getString(R.string.audio_delete_cancel)).performClick()
        compose.runOnIdle { assertEquals(listOf("dismiss"), actions) }
    }

    @Test fun completedMasterDownloadSkipsRedownloadOnlyWhenTheSourceIsVerified() {
        val previous = MeloraSettings.downloadQuality.value
        try {
            MeloraSettings.downloadQuality.value = "master"
            show(
                DownloadCenter.Status.Done, "示例.flac", "已下载（母带档 · 实际音质 flac24bit）",
                audioSpec = AudioSpecification("audio/flac", 192_000, -1, 24),
                sourceQuality = "master",
            )
            val redownload = compose.onNodeWithText("重新下载所选音质")
            acrossThemes {
                compose.onNodeWithText("立即播放").assertIsDisplayed()
                redownload.assertDoesNotExist()
            }
            compose.runOnIdle { current.value = checkNotNull(current.value).copy(sourceQuality = null) }
            redownload.assertIsDisplayed().assertHasClickAction()
        } finally {
            compose.runOnIdle { MeloraSettings.downloadQuality.value = previous }
        }
    }

    @Test fun failedTaskWithAFileRequiresConfirmationInShortWindow() {
        show(DownloadCenter.Status.Failed, "old.flac", fontScale = 1.8f)
        compose.onNodeWithText("old.flac").assertIsDisplayed()
        requestFileDeletion()
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            compose.onNodeWithText(context.getString(R.string.audio_delete_cancel)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.audio_delete_confirm))
                .performScrollTo().assertIsDisplayed().performClick()
        }
        compose.runOnIdle { assertEquals(listOf("delete"), actions) }
    }

    @Test fun replacingTheSavedFileInvalidatesAnOpenConfirmation() {
        show(DownloadCenter.Status.Done, "old.flac")
        requestFileDeletion()
        compose.runOnIdle { current.value = checkNotNull(current.value).copy(fileName = "new.flac") }
        compose.onNodeWithText(context.getString(R.string.audio_delete_confirm)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("dismiss"), actions) }
    }

    @Test fun cancellingATransferDoesNotRequestDeletionOfItsPreviousFile() {
        show(DownloadCenter.Status.Paused, "old.flac")
        compose.onNodeWithText("删除下载任务").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("delete"), actions) }
    }

    @Test fun removingACompletedRecordKeepsItsFile() {
        show(DownloadCenter.Status.Done, "audio.flac")
        compose.onNodeWithText("下载音频").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.audio_delete_action)).assertHasClickAction()
        compose.onNodeWithText("仅移除下载记录").performScrollTo()
            .assertTextContains("保留本地音频文件", substring = true).performClick()
        compose.runOnIdle { assertEquals(listOf("remove"), actions) }
    }

    @Test fun failedDownloadWithoutAFileOnlyOffersRecordRemoval() {
        show(DownloadCenter.Status.Failed)
        compose.onNodeWithText(context.getString(R.string.audio_delete_action)).assertDoesNotExist()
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

    @Test fun downloadListSummarizesLegacyExceptions() {
        val records = DownloadCenter.records as MutableStateFlow<List<DownloadCenter.Record>>
        val previous = records.value
        val visible = mutableStateOf(true)
        try {
            val task = DownloadCenter.Record(
                "failed-download", "示例", null, DownloadCenter.Status.Downloading, 0,
                context.getString(R.string.download_stage_switch), null, 0,
            )
            records.value = listOf(task)
            compose.setContent {
                if (visible.value) MeloraTheme { SongListStateProvider { MyLibraryScreen() } }
            }
            compose.awaitStable("library-shortcuts")
            compose.onNodeWithText("下载").performClick()
            val switching = compose.onNodeWithText(task.detail)
            compose.awaitStable(switching)
            acrossThemes {
                switching.assertIsDisplayed()
                compose.onNodeWithText("0%").assertDoesNotExist()
            }
            val saving = context.getString(R.string.download_stage_save)
            compose.runOnIdle { DownloadCenter.progress(task.id, 99, saving) }
            compose.onNodeWithText(saving).assertIsDisplayed()
            compose.onNodeWithText("99%").assertIsDisplayed()
            compose.runOnIdle { records.value = listOf(task.copy(status = DownloadCenter.Status.Failed, detail = dnsFailure)) }
            val message = compose.onNodeWithText(downloadFailureMessage(context, dnsFailure))
            compose.awaitStable(message)
            message.assertIsDisplayed()
            compose.onNodeWithText("UnknownHostException", substring = true).assertDoesNotExist()
        } finally {
            compose.runOnIdle {
                visible.value = false
                records.value = previous
            }
        }
    }

    @Test fun durationDetailsShowOnlyExpectedAndMeasuredValuesAcrossThemes() {
        val issue = "duration 180 30000 2"
        show(DownloadCenter.Status.Failed, detail = issue, fontScale = 1.5f)
        compose.onNodeWithText(context.getString(R.string.download_error_preview)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.download_show_failure_details)).performScrollTo().performClick()
        acrossThemes {
            compose.onNodeWithText(context.getString(R.string.download_duration_seconds, "30"), substring = true, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun expandedFailureDetailsWrapInShortWindowAndKeepActionsReachable() {
        show(DownloadCenter.Status.Failed, fileName = "audio.flac", detail = dnsFailure, fontScale = 1.8f)
        compose.onNodeWithText(downloadFailureMessage(context, dnsFailure)).assertIsDisplayed()
        val detail = requireNotNull(downloadFailureDiagnostic(dnsFailure))
        val diagnostic = compose.onNodeWithText(detail, useUnmergedTree = true)
        diagnostic.assertDoesNotExist()
        val showDetails = compose.onNodeWithText(context.getString(R.string.download_show_failure_details))
        val hideDetails = compose.onNodeWithText(context.getString(R.string.download_hide_failure_details))

        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            showDetails.performScrollTo().assertIsDisplayed().assertHasClickAction().performClick()
            val layouts = mutableListOf<TextLayoutResult>()
            diagnostic.performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                check(it(layouts))
            }
            val layout = layouts.single()
            assertTrue(layout.lineCount > 1)
            assertFalse(layout.hasVisualOverflow)
            compose.onNodeWithText(context.getString(R.string.audio_delete_action)).performScrollTo().assertIsDisplayed().assertHasClickAction()
            hideDetails.performScrollTo().performClick()
            diagnostic.assertDoesNotExist()
            compose.onNodeWithText("重试下载").performScrollTo().performClick()
        }
        compose.runOnIdle { assertEquals(listOf("retry"), actions) }
    }

    @Test fun diagnosticStaysExpandedWhenSwitchingThemeAndInkMode() {
        show(DownloadCenter.Status.Failed, detail = dnsFailure)
        compose.onNodeWithText(context.getString(R.string.download_show_failure_details)).performScrollTo().performClick()
        acrossThemes {
            compose.onNodeWithText("audio.example.invalid", substring = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("重试下载").performScrollTo().assertHasClickAction()
        }
    }

    private fun acrossThemes(check: () -> Unit) {
        val previous = MeloraSettings.themeMode.value
        val ink = MeloraSettings.eInkMode.value
        try {
            for ((mode, eInk) in listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Light to true)) {
                compose.runOnIdle {
                    MeloraSettings.themeMode.value = mode
                    MeloraSettings.eInkMode.value = eInk
                }
                check()
            }
        } finally {
            compose.runOnIdle {
                MeloraSettings.themeMode.value = previous
                MeloraSettings.eInkMode.value = ink
            }
        }
    }
}
