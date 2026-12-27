package com.leyu.melora.ui.my

import android.graphics.Bitmap
import java.io.File
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.ui.awaitIme
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.*
import com.leyu.melora.playback.sdk.*
import com.leyu.melora.ui.theme.MeloraTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PlaylistImportDuplicateSheetTest {
    @get:Rule val compose = createComposeRule()
    private val source = PlaylistImportLink.parse("https://music.163.com/#/playlist?id=123&original=1")
    private val alias = PlaylistImportLink.parse("https://music.163.com/playlist/123?changed=2")
    private fun song(id: String) = OnlineSong(JSONObject().put("source", "wy").put("songmid", id).put("name", id))
    private val original = UserLibrary.UserPlaylist("first", "手改名称", listOf(song("old")), source, setOf("wy_old"))
    private val loaded = PlaylistImportResult("网易云音乐", "新远端名称", null, listOf(song("new")), 1, 0, true, alias)
    private val library = MutableStateFlow(listOf(original))
    private val creates = AtomicInteger()
    private val commits = AtomicInteger()
    private val updates = AtomicInteger()
    private val imports = AtomicInteger()
    private val dismissed = AtomicInteger()
    private var savedAsCopy = false
    private var savedName = ""
    private var updatedId = ""

    private fun importControl(tag: String): SemanticsNodeInteraction {
        val control = compose.onNodeWithTag(tag)
        if (!control.isDisplayed()) control.performScrollTo()
        return control
    }

    private fun captureDuplicateSheet() {
        compose.awaitStable(importControl("playlist-import-submit"))
        val bitmap = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "qa-import-duplicate.png")
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun show(
        race: Boolean = false,
        membershipComplete: Boolean = true,
        missingDetails: Boolean = false,
        sheetWidthDp: Int? = null,
        fontScale: Float = 1f,
    ) {
        if (race) library.value = emptyList()
        compose.setContent {
            var open by remember { mutableStateOf(true) }
            val density = sheetWidthDp?.let {
                Density((LocalWindowInfo.current.containerSize.width.toFloat() / it).coerceAtLeast(0.1f), fontScale)
            } ?: LocalDensity.current
            CompositionLocalProvider(LocalDensity provides density) {
                MeloraTheme {
                    if (open) PlaylistImportSheet(
                        onDismiss = { dismissed.incrementAndGet(); open = false },
                        onImported = { imports.incrementAndGet(); open = false },
                        onUpdated = { updates.incrementAndGet(); updatedId = it.id; open = false },
                        library = library,
                        readPlaylist = { _, text, _ ->
                            loaded.copy(importSource = PlaylistImportLink.parse(text), membershipComplete = membershipComplete,
                                songs = if (missingDetails) emptyList() else loaded.songs,
                                memberUids = if (missingDetails) original.songs.map { it.uid } else loaded.memberUids,
                                reportedTotal = if (membershipComplete) 1 else 2,
                                unavailableCount = if (missingDetails) 1 else 0,
                                readWarnings = if (membershipComplete) emptyList() else listOf("分页未完整"))
                        },
                        savePlaylist = { name, result, copy ->
                            creates.incrementAndGet()
                            if (race && !copy) {
                                library.value = listOf(original)
                                throw PlaylistAlreadyImportedException(listOf(original))
                            }
                            savedAsCopy = copy
                            savedName = name
                            UserLibrary.UserPlaylist("copy", name, result.songs, result.importSource)
                        },
                        commitUpdate = { preview ->
                            commits.incrementAndGet()
                            assertEquals(source, preview.updated.importSource)
                            assertEquals("手改名称", preview.updated.name)
                            preview.updated
                        },
                    )
                }
            }
        }
        compose.awaitStable(importControl("playlist-import-link"))
        importControl("playlist-import-link").performTextInput(alias.value)
        compose.awaitIme(importControl("playlist-import-link"))
        compose.awaitStable("playlist-import-sheet")
        compose.awaitStable(importControl("playlist-import-submit"))
        importControl("playlist-import-submit").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist-import-name").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun duplicateRoutesToActualUpdateSheetAndOnlyDiffConfirmationUpdates() {
        show()
        captureDuplicateSheet()
        compose.onNodeWithText("已导入此来源").assertExists()
        val dialogId = compose.onNode(isDialog()).fetchSemanticsNode().id
        importControl("playlist-import-submit").assertIsEnabled().performClick()
        compose.onNodeWithTag("playlist-import-sheet").assertDoesNotExist()
        compose.onNodeWithTag("playlist-sync-sheet").assertExists()
        assertEquals("更新必须沿用导入窗口，不重新弹出另一张抽屉", dialogId,
            compose.onNode(isDialog()).fetchSemanticsNode().id)
        assertEquals(0, creates.get()); assertEquals(0, commits.get())
        compose.awaitStable("playlist-sync-submit")
        compose.onNodeWithTag("playlist-sync-submit").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist-sync-preview").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, commits.get())
        compose.onNodeWithText("确认更新").performClick()
        compose.waitUntil(5_000) { updates.get() == 1 }
        assertEquals("first", updatedId)
        assertEquals(0, imports.get()); assertEquals(0, creates.get()); assertEquals(1, commits.get())
    }

    @Test fun duplicateActionsAreGroupedAndRefreshBelongsToTheSource() {
        show()
        compose.onNodeWithText("重新读取").assertDoesNotExist()
        compose.onNodeWithContentDescription("重新读取").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithContentDescription("关闭导入歌单").assertIsDisplayed().assertIsEnabled()
        val (copy, update, source, refresh) = compose.boundsInSameFrame(
            importControl("playlist-import-copy").assertIsDisplayed(),
            importControl("playlist-import-submit").assertIsDisplayed(),
            compose.onNodeWithTag("playlist-import-link-preview"),
            compose.onNodeWithContentDescription("重新读取"),
        )
        assertEquals(copy.top, update.top, 1f)
        assertEquals(copy.height, update.height, 1f)
        assertTrue(source.contains(refresh.center))
        assertEquals(0, creates.get()); assertEquals(0, commits.get())
    }

    @Test fun explicitCopyKeepsEditedNameAndDoesNotUpdateExisting() {
        show()
        val name = compose.onNodeWithTag("playlist-import-name")
        name.performScrollTo().performTextReplacement("我的副本")
        // v2点击注入真实触摸；文本写入结束并不代表Android IME推移窗口的动画已结束。
        compose.awaitIme(name)
        compose.awaitStable(importControl("playlist-import-copy"))
        importControl("playlist-import-copy").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { creates.get() == 1 }
        compose.waitUntil(5_000) { imports.get() == 1 }
        assertTrue(savedAsCopy); assertEquals("我的副本", savedName)
        assertEquals(1, creates.get()); assertEquals(0, updates.get()); assertEquals(0, commits.get())
    }

    @Test fun cancelDuplicateCreatesNothing() {
        show()
        compose.onNodeWithContentDescription("关闭导入歌单").performClick()
        compose.onNodeWithTag("playlist-import-sheet").assertDoesNotExist()
        assertEquals(0, creates.get()); assertEquals(0, commits.get())
    }

    @Test fun multipleCopiesRequireSelectionAndUseTheChosenTarget() {
        library.value = listOf(original, original.copy(id = "second", songs = original.songs + song("extra")))
        show()
        importControl("playlist-import-submit").assertIsNotEnabled()
        compose.onNodeWithTag("playlist-import-target-second").performScrollTo().performClick()
        importControl("playlist-import-submit").assertIsEnabled().performClick()
        compose.awaitStable("playlist-sync-submit")
        compose.onNodeWithTag("playlist-sync-submit").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist-sync-preview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("确认更新").performClick()
        compose.waitUntil(5_000) { updates.get() == 1 }
        assertEquals("second", updatedId); assertEquals(0, creates.get())
    }

    @Test fun manySameNameTargetsRemainReachableAndDistinguishableWithoutShowingIds() {
        library.value = (1..8).map { index ->
            original.copy(
                id = "copy-$index",
                songs = original.songs + if (index == 1) emptyList() else listOf(song("extra-$index")),
            )
        }
        show()
        importControl("playlist-import-submit").assertIsNotEnabled()
        compose.onNodeWithText("手改名称 · 副本1").assertExists()
        compose.onNodeWithText("手改名称 · 副本2").assertExists()
        compose.onNodeWithText("copy-1").assertDoesNotExist()

        (1..8).forEach { index ->
            compose.onNodeWithTag("playlist-import-target-copy-$index").performScrollTo().assertIsDisplayed()
        }
        importControl("playlist-import-copy").assertIsDisplayed()
    }

    @Test fun duplicateDiscoveredAtSaveKeepsPreviewAndOffersUpdateInsteadOfSuccess() {
        show(race = true)
        val name = compose.onNodeWithTag("playlist-import-name")
        name.performScrollTo().performTextReplacement("race draft")
        compose.awaitIme(name)
        compose.awaitStable(importControl("playlist-import-submit"))
        importControl("playlist-import-submit").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("已导入此来源").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("playlist-import-name").assertTextEquals("race draft")
        assertEquals(0, imports.get()); assertEquals(1, creates.get())
        importControl("playlist-import-submit").performClick()
        compose.onNodeWithTag("playlist-sync-sheet").assertExists()
        compose.awaitStable(compose.onNodeWithText("取消"))
        compose.onNodeWithText("取消").performClick()
        assertEquals(0, commits.get()); assertEquals(0, updates.get())
    }

    @Test fun changedSourceAfterRoutingCannotBecomeAnUpdateOfAnotherRemotePlaylist() {
        show()
        importControl("playlist-import-submit").performClick()
        compose.runOnIdle {
            library.value = listOf(original.copy(importSource = PlaylistImportLink.parse("https://music.163.com/playlist?id=999")))
        }
        compose.awaitStable("playlist-sync-submit")
        compose.onNodeWithTag("playlist-sync-submit").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist-sync-error").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("playlist-sync-preview").assertDoesNotExist()
        assertEquals(0, commits.get()); assertEquals(0, creates.get())
    }

    @Test fun deletedSelectedCopyDoesNotSilentlyUpdateTheRemainingOne() {
        library.value = listOf(original, original.copy(id = "second"))
        show()
        compose.onNodeWithTag("playlist-import-target-second").performScrollTo().performClick()
        compose.runOnIdle { library.value = listOf(original) }
        importControl("playlist-import-submit").assertIsNotEnabled()
        assertEquals(0, creates.get()); assertEquals(0, commits.get())
    }

    @Test fun partialCopyIsExplicitAndDuplicateUpdatePreviewsBeforeConfirmingSafeChanges() {
        show(membershipComplete = false, sheetWidthDp = 420)
        val copy = importControl("playlist-import-copy")
        val update = importControl("playlist-import-submit")
        compose.awaitStable(copy)
        val (copyBounds, updateBounds) = compose.boundsInSameFrame(copy, update)
        assertEquals(copyBounds.top, updateBounds.top, 1f)
        assertActionTextFits("另存已获取的 1 首")
        importControl("playlist-import-submit").performClick()
        compose.awaitStable("playlist-sync-sheet")
        val list = compose.onNodeWithTag("playlist-sync-content")
        val submit = compose.onNodeWithTag("playlist-sync-submit")
        if (!submit.isDisplayed()) list.performScrollToNode(hasTestTag("playlist-sync-submit"))
        compose.awaitStable(submit)
        submit.assertIsEnabled().performClick()

        // 短窗需要滚回详情卡，使异步预览所在的列表项进入组合。
        list.performScrollToNode(hasTestTag("playlist-sync-summary"))
        val preview = compose.onNodeWithTag("playlist-sync-preview")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist-sync-preview").fetchSemanticsNodes().isNotEmpty() }
        if (!preview.isDisplayed()) list.performScrollToNode(hasTestTag("playlist-sync-preview"))
        compose.awaitStable(preview)
        compose.onNodeWithTag("playlist-sync-error").assertDoesNotExist()

        val confirm = compose.onNodeWithText("确认部分更新")
        if (!confirm.isDisplayed()) list.performScrollToNode(hasTestTag("playlist-sync-submit"))
        compose.awaitStable(confirm)
        confirm.assertIsEnabled()
        assertEquals(0, commits.get()); assertEquals(0, creates.get())
        confirm.performClick()
        compose.waitUntil(5_000) { updates.get() == 1 }
        assertEquals(1, commits.get()); assertEquals(0, imports.get()); assertEquals(0, creates.get())
    }

    @Test fun narrowPartialCopyStacksActionsAndKeepsTheSongCountReadable() {
        show(membershipComplete = false, sheetWidthDp = 336, fontScale = 1.5f)
        val copy = importControl("playlist-import-copy")
        val update = importControl("playlist-import-submit")
        compose.awaitStable(copy)
        compose.awaitStable(update)
        val (copyBounds, updateBounds) = compose.boundsInSameFrame(copy, update)
        assertTrue("空间不足时次按钮应在主按钮上方", copyBounds.bottom < updateBounds.top)
        assertEquals(copyBounds.width, updateBounds.width, 1f)
        assertActionTextFits("另存已获取的 1 首")
        assertActionTextFits("更新已有歌单")
        copy.assertIsEnabled().performClick()
        compose.waitUntil(5_000) { imports.get() == 1 }
        assertTrue(savedAsCopy)
        assertEquals(0, commits.get())
    }

    @Test fun existingSourceWithoutDetailsAllowsCheckingButNeverCreatesAnEmptyCopy() {
        show(missingDetails = true)
        compose.onNodeWithTag("playlist-import-empty").performScrollTo()
            .assertTextContains("不能另存为副本", substring = true)
        importControl("playlist-import-copy").assertIsNotEnabled().performClick()
        assertEquals(0, creates.get())
        importControl("playlist-import-submit").assertIsEnabled().performClick()
        compose.awaitStable("playlist-sync-submit")
        compose.onNodeWithTag("playlist-sync-submit").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist-sync-preview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("部分更新 · 暂无可保存变化").assertIsDisplayed()
        compose.onNodeWithText("歌单已是最新").assertDoesNotExist()
        compose.onNodeWithText("完成").performClick()
        compose.waitUntil(5_000) { dismissed.get() == 1 }
        compose.onNodeWithTag("playlist-import-sheet").assertDoesNotExist()
        compose.onNodeWithTag("playlist-sync-sheet").assertDoesNotExist()
        assertEquals(1, dismissed.get())
        assertEquals(0, creates.get()); assertEquals(0, commits.get())
        assertEquals(0, imports.get()); assertEquals(0, updates.get())
    }

    private fun assertActionTextFits(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        val layout = layouts.single()
        val lastLine = layout.lineCount - 1
        assertFalse("按钮文案被省略：$text", layout.isLineEllipsized(lastLine))
        assertEquals(text.length, layout.getLineEnd(lastLine, visibleEnd = true))
        val finalGlyph = layout.getBoundingBox(text.lastIndex)
        // 居中段落的字形坐标包含行首留白，和文字节点宽度比较前先扣除该偏移。
        val visibleWidth = finalGlyph.right - layout.getLineLeft(lastLine)
        assertTrue("按钮末字应完整可见：$text", visibleWidth <= layout.size.width + 1f &&
            finalGlyph.bottom <= layout.size.height + 1f)
    }
}
