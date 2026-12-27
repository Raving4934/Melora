package com.leyu.melora.ui.my

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import java.io.File
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.awaitStable
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.*
import com.leyu.melora.playback.sdk.*
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PlaylistUpdateSheetTest {
    @get:Rule val compose = createComposeRule()
    private val link = PlaylistImportLink.parse("https://music.163.com/#/playlist?id=123&tracking=original-long-share-link-kept-exactly")
    private fun song(id: String, name: String = id) =
        OnlineSong(JSONObject().put("source", "wy").put("songmid", id).put("name", name))
    private val local get() = UserLibrary.UserPlaylist("local", "手动名称", listOf(song("旧歌曲")), link, setOf("wy_旧歌曲"))
    private val result get() = PlaylistImportResult("网易云音乐", "远端名称", null,
        (1..80).map { song("新歌曲$it") }, 80, 0, true, link)
    private val commits = AtomicInteger()
    private val reads = AtomicInteger()
    private val dismissed = AtomicInteger()
    private val updated = AtomicInteger()
    private fun show(
        playlist: UserLibrary.UserPlaylist = local,
        widthDp: Float? = null,
        fontScale: Float = 1.3f,
        read: suspend () -> PlaylistImportResult = { result },
        save: suspend (PlaylistSyncPreview) -> UserLibrary.UserPlaylist = { it.updated },
    ) {
        compose.setContent {
            var open by remember { mutableStateOf(true) }
            val density = widthDp?.let {
                Density((LocalWindowInfo.current.containerSize.width.toFloat() / it).coerceAtLeast(0.1f), fontScale)
            } ?: LocalDensity.current
            CompositionLocalProvider(LocalDensity provides density) {
              MeloraTheme {
                if (open) PlaylistUpdateSheet(playlist, onDismiss = { open = false; dismissed.incrementAndGet() },
                    onUpdated = { updated.incrementAndGet(); open = false }, currentPlaylist = { playlist },
                    readPlaylist = { _, _, _ -> reads.incrementAndGet(); read() },
                    commit = { commits.incrementAndGet(); save(it) })
              }
            }
        }
    }
    private fun clickRead() {
        compose.awaitStable("playlist-sync-sheet")
        val submit = compose.onNodeWithTag("playlist-sync-submit")
        if (!submit.isDisplayed()) {
            compose.onNodeWithTag("playlist-sync-content").performScrollToNode(hasTestTag("playlist-sync-submit"))
        }
        compose.awaitStable(submit)
        submit.assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }
    private fun captureSheet(name: String) {
        compose.awaitStable("playlist-sync-sheet")
        val bitmap = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "qa-sync-$name.png")
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun scrollToText(text: String) = compose.onNodeWithTag("playlist-sync-content").performScrollToNode(hasText(text))
    private fun waitPreview() = compose.waitUntil(5_000) {
        compose.onAllNodesWithTag("playlist-sync-preview").fetchSemanticsNodes().isNotEmpty()
    }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        return layouts.single()
    }

    @Test fun differenceListScrollsAndOnlyConfirmationWrites() {
        show(); clickRead(); waitPreview()
        assertEquals(0, commits.get())
        val added = compose.onNodeWithText("新增 80 首").fetchSemanticsNode().boundsInRoot
        val removed = compose.onNodeWithText("移除 1 首").fetchSemanticsNode().boundsInRoot
        assertEquals(added.top, removed.top, 1f)
        assertTrue(added.right < removed.left)
        compose.onNodeWithTag("playlist-sync-content").performScrollToNode(hasTestTag("playlist-sync-rules-detail"))
        compose.onNodeWithTag("playlist-sync-rules-detail").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("确认更新").assertIsDisplayed()
        scrollToText("+ 新歌曲80")
        compose.onNodeWithText("+ 新歌曲80").assertIsDisplayed()
        scrollToText("− 旧歌曲")
        compose.onNodeWithText("− 旧歌曲").assertIsDisplayed()
        // Footer remains visible even when the diff is scrolled to its end.
        compose.onNodeWithText("确认更新").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { commits.get() == 1 }
    }

    @Test fun incompleteResultPreviewsSafePartialChangesAndOnlyConfirmationWrites() {
        show(read = { result.copy(membershipComplete = false, reportedTotal = 160, readWarnings = listOf("分页失败")) }, save = { preview ->
            assertTrue(preview.isPartial)
            assertTrue(preview.deletionsDeferred)
            assertTrue(preview.removed.isEmpty())
            assertEquals(local.songs.first().uid, preview.updated.songs.first().uid)
            preview.updated
        })
        clickRead(); waitPreview()
        compose.onNodeWithText("部分更新预览 · 更新后 81 首").assertIsDisplayed()
        compose.onNodeWithText("歌单已是最新").assertDoesNotExist()
        compose.onNodeWithTag("playlist-sync-content").performScrollToNode(hasTestTag("playlist-sync-partial-note"))
        compose.onNodeWithText("原歌单尚未读全，本次保留旧歌和现有顺序，只添加已读取的新歌并更新已有信息。").assertIsDisplayed()
        assertEquals(0, commits.get())
        compose.onNodeWithTag("playlist-sync-submit").assertTextContains("确认部分更新").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { updated.get() == 1 }
        assertEquals(1, commits.get())
    }

    @Test fun partialOrderOnlyCorrectionExplainsSourceOrderAndRequiresConfirmation() {
        val before = local.copy(songs = listOf(song("歌曲A"), song("歌曲B")),
            lastSyncedUids = setOf("wy_歌曲A", "wy_歌曲B"))
        val reordered = result.copy(songs = before.songs.reversed(), memberUids = listOf("wy_歌曲B", "wy_歌曲A"),
            reportedTotal = 3, membershipComplete = false, memberOrderComplete = true, unavailableCount = 1)
        show(playlist = before, read = { reordered }, save = { preview ->
            assertTrue(preview.sourceOrderApplied)
            assertTrue(preview.deletionsDeferred)
            assertTrue(preview.added.isEmpty())
            assertTrue(preview.removed.isEmpty())
            assertEquals(listOf("wy_歌曲B", "wy_歌曲A"), preview.updated.songs.map { it.uid })
            preview.updated
        })
        clickRead(); waitPreview()
        compose.onNodeWithText("部分更新预览 · 更新后 2 首").assertIsDisplayed()
        compose.onNodeWithText("新增 0 首").assertIsDisplayed()
        compose.onNodeWithText("移除 0 首").assertIsDisplayed()
        compose.onNodeWithText("歌曲数量未变，将更新顺序、歌曲信息或来源记录。").assertIsDisplayed()
        compose.onNodeWithTag("playlist-sync-content").performScrollToNode(hasTestTag("playlist-sync-partial-note"))
        compose.onNodeWithText("歌曲列表已读完，但部分歌曲无法识别。已识别歌曲按原歌单顺序排列，其他旧歌保留在后面，本次不移除旧歌。")
            .assertIsDisplayed()
        assertEquals(0, commits.get())
        compose.onNodeWithTag("playlist-sync-submit").assertTextContains("确认部分更新").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { updated.get() == 1 }
        assertEquals(1, commits.get())
    }

    @Test fun partialNoOpShowsIncompleteStateAndCompletesWithoutReportingASave() {
        show(read = { result.copy(songs = local.songs, memberUids = local.songs.map { it.uid }, reportedTotal = 2,
            membershipComplete = false, readWarnings = listOf("分页失败")) })
        clickRead(); waitPreview()
        compose.onNodeWithText("部分更新 · 暂无可保存变化").assertIsDisplayed()
        captureSheet("partial-noop")
        compose.onNodeWithText("歌单已是最新").assertDoesNotExist()
        compose.onNodeWithText("与原歌单一致，无需更新。").assertDoesNotExist()
        compose.onNodeWithText("完成").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { dismissed.get() == 1 }
        assertEquals(0, commits.get())
        assertEquals(0, updated.get())
    }

    @Test fun completeMembershipWithMissingDetailsShowsTheDifferentRemovalRule() {
        val before = local.copy(songs = local.songs + song("已移除歌曲"), lastSyncedUids = setOf("wy_旧歌曲", "wy_已移除歌曲"))
        val remote = result.copy(songs = listOf(song("新歌曲")), memberUids = listOf("wy_旧歌曲", "wy_新歌曲"),
            reportedTotal = 2, unavailableCount = 1)
        show(playlist = before, read = { remote }, save = { preview ->
            assertTrue(preview.isPartial)
            assertFalse(preview.deletionsDeferred)
            assertEquals(listOf("wy_已移除歌曲"), preview.removed.map { it.uid })
            assertEquals(listOf("wy_旧歌曲", "wy_新歌曲"), preview.updated.songs.map { it.uid })
            preview.updated
        })
        clickRead(); waitPreview()
        compose.onNodeWithText("部分更新预览 · 更新后 2 首").assertIsDisplayed()
        compose.onNodeWithText("移除 1 首").assertIsDisplayed()
        compose.onNodeWithTag("playlist-sync-content").performScrollToNode(hasTestTag("playlist-sync-partial-note"))
        compose.onNodeWithText("歌曲名单已读全。缺少信息的旧歌保留原信息，移除操作仅依据已确认的歌曲名单。").assertIsDisplayed()
        compose.onNodeWithText("确认部分更新").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { updated.get() == 1 }
        assertEquals(1, commits.get())
    }

    @Test fun cancelDuringLoadingDoesNotSave() {
        val gate = CompletableDeferred<PlaylistImportResult>()
        show(read = { gate.await() }); clickRead()
        compose.waitUntil(5_000) { reads.get() == 1 }
        compose.awaitStable("playlist-sync-submit")
        compose.onNodeWithTag("playlist-sync-submit").assertIsNotEnabled().performClick()
        assertEquals(1, reads.get())
        compose.onNodeWithText("取消").performClick()
        compose.waitUntil(5_000) { dismissed.get() == 1 }
        gate.complete(result)
        compose.waitForIdle(); assertEquals(0, commits.get())
    }

    @Test fun firstUpdateOfImportedPlaylistWithoutBaselineKeepsSafeMerge() {
        show(playlist = local.copy(lastSyncedUids = null))
        compose.onNodeWithTag("playlist-sync-submit").assertIsEnabled()
        compose.onNodeWithTag("playlist-sync-link").assertDoesNotExist()
        clickRead(); waitPreview()
        compose.onNodeWithText("首次更新保留全部现有歌曲，仅合并原歌单内容，不推断历史删除记录。")
            .assertIsDisplayed()
        compose.onNodeWithText("确认更新").assertIsDisplayed().assertIsEnabled()
        assertEquals(0, commits.get())
    }

    @Test fun unchangedPreviewCompletesWithoutCommitting() {
        show(read = { result.copy(songs = local.songs, memberUids = local.songs.map { it.uid }, reportedTotal = 1) })
        clickRead(); waitPreview()
        compose.onNodeWithText("歌单已是最新").assertIsDisplayed()
        captureSheet("unchanged")
        compose.onNodeWithText("取消").assertDoesNotExist()
        compose.onNodeWithText("完成").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { dismissed.get() == 1 }
        compose.onNodeWithTag("playlist-sync-sheet").assertDoesNotExist()
        assertEquals(0, commits.get())
    }

    @Test fun unchangedPreviewCanReadAgainWithoutCommitting() {
        show(read = { result.copy(songs = local.songs, memberUids = local.songs.map { it.uid }, reportedTotal = 1) })
        clickRead(); waitPreview()
        compose.onNodeWithText("重新读取").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { reads.get() == 2 }
        waitPreview()
        assertEquals(0, commits.get())
        assertEquals(0, dismissed.get())
    }

    @Test fun rulesAreAlwaysVisibleWithoutDisclosureWhileOriginalSourceStaysCollapsibleAndCopyable() {
        show()
        val sheet = compose.onNodeWithTag("playlist-sync-sheet")
        compose.awaitStable(sheet)
        val view = (sheet.fetchSemanticsNode().root as ViewRootForTest).view
        fun awaitSheetFocus() = compose.waitUntil(5_000) {
            compose.runOnUiThread { view.hasWindowFocus() }
        }
        fun scrollToVisibleText(text: String): SemanticsNodeInteraction {
            scrollToText(text)
            val node = compose.onNodeWithText(text).performScrollTo()
            compose.awaitStable(node)
            return node.assertIsDisplayed()
        }

        awaitSheetFocus()
        compose.onNodeWithText(link.value).assertDoesNotExist()
        compose.onNodeWithTag("playlist-sync-rules-detail").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("更新规则").assertDoesNotExist()
        val disclosure = scrollToVisibleText("来源详情")
        disclosure.performClick().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"))
        compose.awaitStable(sheet)
        scrollToVisibleText(link.value)
        scrollToVisibleText("复制链接")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        awaitSheetFocus()
        compose.runOnIdle {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertEquals(link.value, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        }
        scrollToVisibleText("来源详情").performClick()
        compose.onNodeWithText(link.value).assertDoesNotExist()
        compose.onNodeWithTag("playlist-sync-content").performScrollToNode(hasTestTag("playlist-sync-rules-detail"))
        compose.onNodeWithTag("playlist-sync-rules-detail").assertIsDisplayed().assertHasNoClickAction()
        compose.onAllNodesWithTag("playlist-sync-rules-detail").assertCountEquals(1)
        compose.onNodeWithTag("playlist-sync-rules-detail").assertTextEquals(PLAYLIST_UPDATE_RULES)
    }

    @Test fun rulesUseReadableSupportingTextInEveryAppearance() {
        val previousTheme = MeloraSettings.themeMode.value
        val previousEInk = MeloraSettings.eInkMode.value
        try {
            show()
            fun checkRules(theme: ThemeMode, eInk: Boolean, name: String) {
                val dark = theme == ThemeMode.Dark && !eInk
                compose.runOnIdle {
                    MeloraSettings.themeMode.value = theme
                    MeloraSettings.eInkMode.value = eInk
                }
                compose.waitUntil(5_000) { MeloraAppearance.isDark == dark && MeloraAppearance.isEInk == eInk }
                compose.onNodeWithTag("playlist-sync-content").performScrollToNode(hasTestTag("playlist-sync-rules-detail"))
                val rules = compose.onNodeWithTag("playlist-sync-rules-detail").assertIsDisplayed()
                val style = rules.textLayout().layoutInput.style
                assertEquals(MeloraAppearance.palette(dark, eInk).textSub, style.color)
                assertEquals(12.sp, style.fontSize)
                captureSheet("rules-$name")
            }
            checkRules(ThemeMode.Light, eInk = false, name = "light")
            checkRules(ThemeMode.Dark, eInk = false, name = "dark")
            checkRules(ThemeMode.Light, eInk = true, name = "eink")
        } finally {
            compose.runOnIdle {
                MeloraSettings.themeMode.value = previousTheme
                MeloraSettings.eInkMode.value = previousEInk
            }
        }
    }

    @Test fun savingDisablesBothActionsAndCannotCommitTwice() {
        val gate = CompletableDeferred<Unit>()
        show(save = { gate.await(); it.updated }); clickRead(); waitPreview()
        compose.onNodeWithText("确认更新").performClick()
        compose.waitUntil(5_000) { commits.get() == 1 }
        compose.onNodeWithTag("playlist-sync-submit").assertIsNotEnabled().performClick()
        compose.onNodeWithText("重新读取").assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertEquals(1, commits.get())
        assertEquals(1, reads.get())
        assertEquals(0, dismissed.get())
        gate.complete(Unit)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist-sync-sheet").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun saveErrorRemainsVisibleAndOffersRetrySave() {
        show(save = { if (commits.get() == 1) throw java.io.IOException("磁盘已满") else it.updated })
        clickRead(); waitPreview()
        scrollToText("− 旧歌曲")
        compose.onNodeWithText("确认更新").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist-sync-error").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("playlist-sync-error").assertIsDisplayed()
        assertEquals(0, updated.get())
        compose.onNodeWithText("重试保存").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { updated.get() == 1 }
        assertEquals(2, commits.get())
        assertEquals(1, reads.get())
    }
    @Test fun readingAndUnchangedResultKeepFooterStableAndShowNameOnlyOnce() {
        val gate = CompletableDeferred<PlaylistImportResult>()
        show(read = { gate.await() })
        compose.awaitStable("playlist-sync-sheet")
        compose.onAllNodesWithText(local.name).assertCountEquals(1)
        compose.onNodeWithTag("playlist-sync-summary").assertIsDisplayed()
        compose.onNodeWithText(link.value).assertDoesNotExist()
        captureSheet("ready")
        val initial = compose.onNodeWithTag("playlist-sync-submit").fetchSemanticsNode().boundsInRoot
        clickRead()
        compose.waitUntil(5_000) { reads.get() == 1 }
        compose.awaitStable("playlist-sync-submit")
        val loading = compose.onNodeWithTag("playlist-sync-submit").fetchSemanticsNode().boundsInRoot
        gate.complete(result.copy(songs = local.songs, memberUids = local.songs.map { it.uid }, reportedTotal = 1))
        waitPreview()
        compose.awaitStable("playlist-sync-submit")
        val complete = compose.onNodeWithTag("playlist-sync-submit").fetchSemanticsNode().boundsInRoot
        assertEquals(initial.top, loading.top, 2f)
        assertEquals(initial.top, complete.top, 2f)
        assertEquals(initial.height, complete.height, 1f)
        compose.onNodeWithText("完成").assertIsDisplayed().assertIsEnabled()
        assertEquals(0, commits.get())
    }

    @Test fun compactLargeFontKeepsActionsReachableWhileDiffAndSourceScroll() {
        show(widthDp = 256f)
        clickRead(); waitPreview()
        scrollToText("来源详情")
        compose.onNodeWithText("来源详情").performClick()
        scrollToText("复制链接")
        compose.onNodeWithText("复制链接").assertIsDisplayed()
        scrollToText("− 旧歌曲")
        val confirm = compose.onNodeWithText("确认更新")
        if (!confirm.isDisplayed()) scrollToText("确认更新")
        confirm.assertIsDisplayed().assertIsEnabled()
        captureSheet("compact")
        assertEquals(0, commits.get())
        confirm.performClick()
        compose.waitUntil(5_000) { commits.get() == 1 && updated.get() == 1 }
    }

    @Test fun compactLargeFontStacksCountsAndKeepsTheRecordingVersionVisible() {
        val longTitle = "留在今天重逢的漫长夜晚 (Live)"
        val oldSongs = listOf(song("现场版", longTitle)) + (2..1000).map { song("旧歌曲$it") }
        val newSongs = (1..1000).map { song("新歌曲$it") }
        show(
            playlist = local.copy(songs = oldSongs, lastSyncedUids = oldSongs.map { it.uid }.toSet()),
            widthDp = 260f,
            fontScale = 1.5f,
            read = { result.copy(songs = newSongs, memberUids = newSongs.map { it.uid }, reportedTotal = newSongs.size) },
        )
        clickRead()
        compose.onNodeWithTag("playlist-sync-content").performScrollToKey("playlist")
        waitPreview()
        val added = compose.onNodeWithText("新增 1000 首")
        val removed = compose.onNodeWithText("移除 1000 首")
        for (count in listOf(added, removed)) {
            val layout = count.performScrollTo().assertIsDisplayed().textLayout()
            assertEquals(1, layout.lineCount)
            assertFalse(layout.isLineEllipsized(0))
            assertEquals(layout.layoutInput.text.length, layout.getLineEnd(0, visibleEnd = true))
            assertTrue(layout.getLineRight(0) <= layout.size.width + 1f)
        }
        val addedBounds = added.getUnclippedBoundsInRoot()
        val removedBounds = removed.getUnclippedBoundsInRoot()
        assertTrue(addedBounds.bottom <= removedBounds.top)
        assertEquals(addedBounds.left.value, removedBounds.left.value, 1f)
        captureSheet("large-counts")

        val removedTitle = "− $longTitle"
        compose.onNodeWithTag("playlist-sync-content").performScrollToKey("remove:wy_现场版")
        val layout = compose.onNodeWithText(removedTitle).assertIsDisplayed().textLayout()
        assertEquals(2, layout.lineCount)
        assertFalse(layout.isLineEllipsized(1))
        assertEquals(removedTitle.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

}
