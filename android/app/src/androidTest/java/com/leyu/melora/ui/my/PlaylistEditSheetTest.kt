package com.leyu.melora.ui.my

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.ui.awaitIme
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaylistEditSheetTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val createTitle get() = compose.onNodeWithText(context.getString(R.string.playlist_create_action))
    private val importAction get() = compose.onNodeWithText(context.getString(R.string.playlist_import_link))
    private val createAction get() = compose.onNodeWithText(context.getString(R.string.playlist_create_confirm))
    private val cancelAction get() = compose.onNodeWithText(context.getString(android.R.string.cancel))

    @Test fun createHasOneClickableImportOnTheRightOfTheTitle() {
        var imports = 0
        var confirmations = 0
        var dismissals = 0
        val importing = mutableStateOf(false)
        compose.setContent {
            MeloraTheme {
                if (importing.value) PlaylistImportSheet(onDismiss = {}, onImported = { confirmations++ })
                else PlaylistEditSheet(onImport = { imports++; importing.value = true }, onDismiss = { dismissals++ },
                    onConfirm = { confirmations++ })
            }
        }
        val entry = importAction
        val input = compose.onNode(hasSetTextAction())
        // 此处验证真实键盘下的标题布局与点击，自动聚焦时序由单独用例检查。
        compose.awaitStable(input)
        input.performClick()
        try {
            compose.awaitIme(input)
        } catch (timeout: ComposeTimeoutException) {
            val node = runCatching { input.fetchSemanticsNode() }.getOrNull()
            val view = (node?.root as? ViewRootForTest)?.view
            val window = compose.runOnIdle {
                val insets = view?.let(ViewCompat::getRootWindowInsets)
                "windowFocused=${view?.hasWindowFocus()}, imeVisible=${insets?.isVisible(WindowInsetsCompat.Type.ime())}, " +
                    "imeInsets=${insets?.getInsets(WindowInsetsCompat.Type.ime())}"
            }
            val focused = node?.config?.getOrNull(SemanticsProperties.Focused)
            val visible = createTitle.isDisplayed()
            throw AssertionError("真实键盘未出现。$window, inputFocused=$focused, sheetVisible=$visible", timeout)
        }
        compose.awaitStable(entry)
        compose.onAllNodesWithText(context.getString(R.string.playlist_import_link)).assertCountEquals(1)
        compose.onNodeWithText("从链接导入歌单").assertDoesNotExist()
        compose.onNodeWithText("为喜欢的音乐留一个位置").assertDoesNotExist()
        createTitle.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        entry.assertHasClickAction().assertTouchHeightIsEqualTo(48.dp)
        entry.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val (title, action, field) = compose.boundsInSameFrame(createTitle, entry, input)
        assertTrue("入口应位于标题右侧、名称输入框之上", action.left >= title.right && action.bottom <= field.top)
        assertEquals("入口与标题应在同一行居中对齐", title.center.y, action.center.y, 1f)
        val screenshot = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        File(context.cacheDir, "playlist-create-title.png")
            .outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        entry.performClick()
        compose.awaitStable("playlist-import-sheet")
        compose.onNodeWithText("导入歌单").assertIsDisplayed()
        createTitle.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, imports)
            assertEquals(0, confirmations)
            assertEquals(0, dismissals)
        }
    }

    @Test fun createRequestsFocusOnlyAfterTheSheetFinishesExpanding() {
        val wasAutoAdvance = compose.mainClock.autoAdvance
        try {
            compose.mainClock.autoAdvance = false
            compose.setContent {
                MeloraTheme {
                    PlaylistEditSheet(onDismiss = {}, onConfirm = {})
                }
            }

            val title = createTitle
            val entry = compose.onNode(hasSetTextAction())
            compose.waitForIdle()
            val initialTop = title.fetchSemanticsNode().boundsInRoot.top
            var observedEntranceMotion = false
            var advancedFrames = 0
            while (advancedFrames < 12 && !observedEntranceMotion) {
                compose.mainClock.advanceTimeByFrame()
                observedEntranceMotion = title.fetchSemanticsNode().boundsInRoot.top != initialTop
                advancedFrames++
            }
            assertTrue("应采到抽屉入场中的中间帧", observedEntranceMotion)
            entry.assertIsNotFocused()

            compose.mainClock.advanceTimeBy(1_000)
            compose.mainClock.autoAdvance = true
            compose.awaitIme(entry)
            entry.assertIsFocused()
        } finally {
            compose.mainClock.autoAdvance = wasAutoAdvance
        }
    }

    @Test fun closingDuringSheetEntryCancelsPendingFocus() {
        val open = mutableStateOf(false)
        val wasAutoAdvance = compose.mainClock.autoAdvance
        try {
            compose.setContent {
                MeloraTheme {
                    if (open.value) {
                        PlaylistEditSheet(onDismiss = { open.value = false }, onConfirm = {})
                    }
                }
            }
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { open.value = true }
            compose.mainClock.advanceTimeByFrame()

            val title = createTitle
            val entry = compose.onNode(hasSetTextAction())
            val sheetView = (entry.fetchSemanticsNode().root as ViewRootForTest).view
            val initialTop = title.fetchSemanticsNode().boundsInRoot.top
            var observedEntranceMotion = false
            var advancedFrames = 0
            while (advancedFrames < 12 && !observedEntranceMotion) {
                compose.mainClock.advanceTimeByFrame()
                observedEntranceMotion = title.fetchSemanticsNode().boundsInRoot.top != initialTop
                advancedFrames++
            }
            assertTrue("关闭前抽屉应已开始进入动画", observedEntranceMotion)
            entry.assertIsNotFocused()

            compose.runOnIdle { open.value = false }
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()

            entry.assertDoesNotExist()
            assertFalse(
                "关闭后取消的自动聚焦不能再弹出键盘",
                ViewCompat.getRootWindowInsets(sheetView)?.isVisible(WindowInsetsCompat.Type.ime()) == true,
            )
        } finally {
            compose.mainClock.autoAdvance = wasAutoAdvance
        }
    }

    @Test fun renameKeepsPlainSubtitleAndNeverOffersImport() {
        var imports = 0
        var confirmed: String? = null
        compose.setContent {
            MeloraTheme {
                PlaylistEditSheet(initialName = "原歌单", isRename = true, onImport = { imports++ },
                    onDismiss = {}, onConfirm = { confirmed = it })
            }
        }
        compose.awaitStable(compose.onNodeWithText("输入新的歌单标题"))
        compose.onNodeWithText("输入新的歌单标题").assert(hasNoClickAction())
        importAction.assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextReplacement("新的名称")
        val save = compose.onNodeWithText("保存修改").performScrollTo()
        compose.awaitStable(save)
        save.performClick()
        compose.runOnIdle { assertEquals("新的名称", confirmed); assertEquals(0, imports) }
    }

    @Test fun createActionsStayTheSameSizeAndRequireANonblankName() {
        val open = mutableStateOf(true)
        var confirmed: String? = null
        compose.setContent {
            MeloraTheme {
                if (open.value) PlaylistEditSheet(onDismiss = { open.value = false }, onConfirm = { confirmed = it })
            }
        }
        val input = compose.onNode(hasSetTextAction())
        compose.awaitStable(input)
        compose.awaitIme(input)
        compose.onNodeWithText(context.getString(R.string.playlist_name_hint), useUnmergedTree = true)
            .assertIsDisplayed()
        importAction.assertDoesNotExist()
        val create = createAction.performScrollTo().assertIsNotEnabled()
        val cancel = cancelAction.assertIsDisplayed()
        compose.awaitStable(create)
        val (cancelBounds, emptyBounds) = compose.boundsInSameFrame(cancel, create)
        assertEquals(cancelBounds.width, emptyBounds.width, 1f)
        assertEquals(cancelBounds.height, emptyBounds.height, 1f)
        assertEquals(cancelBounds.top, emptyBounds.top, 1f)

        input.performScrollTo().performTextReplacement("   ")
        create.performScrollTo().assertIsNotEnabled()
        input.performScrollTo().performImeAction()
        compose.runOnIdle { assertNull(confirmed); assertTrue(open.value) }
        input.performTextReplacement("  本周喜欢  ")
        create.performScrollTo().assertIsEnabled()
        val filledBounds = compose.awaitStable(create)
        assertEquals(emptyBounds.width, filledBounds.width, 1f)
        assertEquals(emptyBounds.height, filledBounds.height, 1f)
        assertEquals(emptyBounds.top, filledBounds.top, 1f)

        create.performClick()
        compose.waitUntil(5_000) { !open.value }
        compose.runOnIdle { assertEquals("本周喜欢", confirmed) }
    }

    @Test fun shortDialogWithLargeTextKeepsSuggestionsAndActionsReachable() {
        val open = mutableStateOf(true)
        var confirmed: String? = null
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                MeloraTheme {
                    if (open.value) PlaylistEditSheet(
                        onImport = {},
                        onDismiss = { open.value = false },
                        onConfirm = { confirmed = it },
                    )
                }
            }
        }
        val input = compose.onNode(hasSetTextAction())
        compose.awaitStable(input)
        compose.awaitIme(input)
        // 键盘与入场由其他用例验证。这里限定原生 Dialog 的可用视口。
        val view = (input.fetchSemanticsNode().root as ViewRootForTest).view
        Espresso.closeSoftKeyboard()
        compose.waitUntil(5_000) {
            compose.runOnIdle { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        }

        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            createTitle.performScrollTo().assertIsDisplayed()
            importAction.performScrollTo().assertIsDisplayed().assertHasClickAction()
            val row = compose.onNodeWithTag("playlist-name-suggestions")
            compose.awaitStable(row.performScrollTo())
            val names = context.resources.getStringArray(R.array.playlist_name_suggestions)
            val first = compose.onNodeWithText(names[0]).assertIsDisplayed()
            val second = compose.onNodeWithText(names[1]).assertIsDisplayed()
            val last = compose.onNodeWithText(names.last()).assertIsNotDisplayed()
            val (left, right) = compose.boundsInSameFrame(first, second)
            assertTrue(right.left >= left.right)
            assertEquals(left.center.y, right.center.y, 1f)
            val horizontalScroll = row.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
            row.performTouchInput { swipeLeft(durationMillis = 500) }
            compose.awaitStable(row)
            assertTrue(compose.runOnIdle { horizontalScroll.value() > 0f })

            row.performScrollToIndex(names.lastIndex)
            val lastBounds = compose.awaitStable(last)
            val lastNode = last.fetchSemanticsNode()
            assertEquals(lastNode.size.height.toFloat(), lastBounds.height, 1f)
            assertEquals(lastNode.size.width.toFloat(), lastBounds.width, 1f)
            assertTrue("推荐名整行均应可点", lastNode.size.height >= with(compose.density) { 48.dp.roundToPx() })
            last.assertHasClickAction().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            last.performTouchInput { click(center) }
            input.performScrollTo().assertIsDisplayed().assertTextEquals(names.last())
            createAction.performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.runOnIdle { assertNull(confirmed); assertTrue(open.value) }

            compose.onNodeWithContentDescription(context.getString(R.string.playlist_name_clear))
                .performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithText(context.getString(R.string.playlist_name_hint), useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed()
            createAction.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            cancelAction.performScrollTo().assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { !open.value }
            compose.runOnIdle { assertNull(confirmed) }
        }
    }

    @Test fun renameAppendsAtTheEndAndSubmitsThroughIme() {
        val open = mutableStateOf(true)
        var confirmed: String? = null
        compose.setContent {
            MeloraTheme {
                if (open.value) PlaylistEditSheet(
                    initialName = "已有歌单",
                    isRename = true,
                    onDismiss = { open.value = false },
                    onConfirm = { confirmed = it },
                )
            }
        }
        val field = compose.onNode(hasSetTextAction())
        compose.awaitStable(field)
        field.assertIsFocused().performTextInput(" · 新名称")
        field.performImeAction()
        compose.waitUntil(5_000) { !open.value }
        assertEquals("已有歌单 · 新名称", confirmed)
    }

    @Test fun sameFrameHeaderBoundsIgnoreParentMovementButPreserveRealMisalignment() {
        val parentOffset = mutableStateOf(0.dp)
        val actionOffset = mutableStateOf(0.dp)
        compose.setContent {
            MeloraTheme {
                Row(Modifier.offset { IntOffset(0, parentOffset.value.roundToPx()) }) {
                    Text("标题")
                    Text("操作", Modifier.offset { IntOffset(0, actionOffset.value.roundToPx()) })
                }
            }
        }
        val title = compose.onNodeWithText("标题")
        val action = compose.onNodeWithText("操作")
        val (before, _) = compose.boundsInSameFrame(title, action)
        compose.runOnIdle { parentOffset.value = 80.dp }
        val (movedTitle, movedAction) = compose.boundsInSameFrame(title, action)
        // 确定性反例：混用移动前后的两份坐标会误报错位，同帧结果仍必须严格对齐。
        assertTrue(kotlin.math.abs(before.center.y - movedAction.center.y) > 1f)
        assertEquals(movedTitle.center.y, movedAction.center.y, 1f)
        compose.runOnIdle { actionOffset.value = 8.dp }
        val (misalignedTitle, misalignedAction) = compose.boundsInSameFrame(title, action)
        assertTrue("真实的子节点错位不能被同帧采样抹平", kotlin.math.abs(misalignedTitle.center.y - misalignedAction.center.y) > 1f)
    }

    @Test fun narrowHeaderAtLargeFontKeepsImportLabelOnOneLine() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.6f)) {
                MeloraTheme {
                    Box(Modifier.requiredWidth(320.dp).padding(16.dp)) {
                        PlaylistCreateHeader(onImportClick = {})
                    }
                }
            }
        }
        val entry = importAction
        compose.awaitStable(entry)
        val layouts = mutableListOf<TextLayoutResult>()
        entry.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        assertEquals(1, layouts.single().lineCount)
        val layout = layouts.single()
        assertFalse(layout.didOverflowHeight)
        assertFalse(layout.isLineEllipsized(0))
        // 用实际文字边界验证裁切，避免段落浮点宽度取整导致误判。
        assertTrue(layout.getLineRight(0) <= layout.size.width)
        assertEquals(context.getString(R.string.playlist_import_link).length, layout.getLineEnd(0))
        val (title, action) = compose.boundsInSameFrame(createTitle, entry)
        assertTrue(action.left >= title.right)
        assertEquals(title.center.y, action.center.y, 1f)
        entry.assertHasClickAction()
    }
}
