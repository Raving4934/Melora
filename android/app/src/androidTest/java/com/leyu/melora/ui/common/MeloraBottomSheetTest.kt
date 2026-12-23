package com.leyu.melora.ui.common

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.core.graphics.ColorUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.ComponentBlurMode
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.LocalComponentBlurMode
import com.leyu.melora.ui.theme.MeloraTheme
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val SHEET_CONTENT_TAG = "melora-bottom-sheet-test-content"
private typealias SheetDismissRequest = (() -> Unit) -> Unit

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class MeloraBottomSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun shortLargeTextFormInRealDialogCanReachOptionsAndActions() {
        var confirms = 0
        compose.setContent {
            MeloraTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                    MeloraBottomSheet(onDismissRequest = {}, sheetState = rememberMeloraBottomSheetState(true)) {
                        MeloraSheetForm(
                            modifier = Modifier.width(300.dp).height(220.dp).testTag(SHEET_CONTENT_TAG),
                            header = { Text("表单标题", fontSize = 20.sp) },
                            actions = { TextButton(onClick = { confirms++ }) { Text("确认保存") } },
                        ) { body ->
                            Column(body) {
                                repeat(8) { Text("选项 ${it + 1}", fontSize = 20.sp) }
                            }
                        }
                    }
                }
            }
        }
        compose.awaitStable(SHEET_CONTENT_TAG)
        compose.onNode(isDialog()).assertExists()
        compose.onNodeWithText("选项 8").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("确认保存").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, confirms)
    }

    @Test
    fun shortLargeTextLazyListKeepsDeferredRowsAndActionsReachable() {
        var confirms = 0
        compose.setContent {
            MeloraTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                    MeloraBottomSheet(onDismissRequest = {}, sheetState = rememberMeloraBottomSheetState(true)) {
                        MeloraSheetList(
                            modifier = Modifier.width(300.dp).height(220.dp),
                            listModifier = Modifier.testTag(SHEET_CONTENT_TAG),
                            header = { Text("列表标题", fontSize = 20.sp) },
                            actions = { TextButton(onClick = { confirms++ }) { Text("应用选择") } },
                        ) {
                            items(12) { index -> Text("记录 ${index + 1}", fontSize = 20.sp) }
                        }
                    }
                }
            }
        }
        compose.awaitStable(SHEET_CONTENT_TAG)
        compose.onNode(isDialog()).assertExists()
        val list = compose.onNodeWithTag(SHEET_CONTENT_TAG)
        list.performScrollToNode(hasText("记录 12"))
        compose.onNodeWithText("记录 12").assertIsDisplayed()
        list.performScrollToNode(hasText("应用选择"))
        compose.onNodeWithText("应用选择").assertIsDisplayed().performClick()
        assertEquals(1, confirms)
    }

    @Test
    fun backPreviewTranslatesWithoutScalingAndCanBeCancelledOrCommitted() {
        lateinit var dispatcher: OnBackPressedDispatcher
        var dismissed = 0
        compose.setContent {
            MeloraTheme {
                MeloraBottomSheet(
                    onDismissRequest = { dismissed++ },
                    sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true),
                ) {
                    val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
                    SideEffect { dispatcher = owner.onBackPressedDispatcher }
                    Box(Modifier.fillMaxWidth().height(240.dp)) {
                        Box(Modifier.fillMaxWidth().height(48.dp).testTag(SHEET_CONTENT_TAG))
                    }
                }
            }
        }
        compose.awaitStable(SHEET_CONTENT_TAG)
        fun bounds() = compose.onNodeWithTag(SHEET_CONTENT_TAG).fetchSemanticsNode().boundsInRoot
        fun preview() {
            compose.runOnIdle {
                dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 100f, 0f, BackEventCompat.EDGE_LEFT))
                dispatcher.dispatchOnBackProgressed(BackEventCompat(200f, 100f, 0.8f, BackEventCompat.EDGE_LEFT))
            }
            compose.waitForIdle()
        }
        val initial = bounds()
        preview()
        val moving = bounds()
        assertTrue("返回时抽屉应向下移动 $initial -> $moving", moving.top > initial.top)
        assertEquals(initial.left, moving.left, 1f)
        assertEquals(initial.width, moving.width, 1f)
        assertEquals(initial.height, moving.height, 1f)
        compose.runOnIdle { dispatcher.dispatchOnBackCancelled() }
        compose.waitForIdle()
        assertEquals(initial.top, bounds().top, 1f)
        assertEquals(0, dismissed)
        preview()
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnUiThread { dispatcher.onBackPressed() }
            compose.mainClock.advanceTimeBy(48)
            assertTrue(bounds().top >= moving.top)
            compose.runOnUiThread { dispatcher.onBackPressed() }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun backRespectsPartialAnchorAndDismissVeto() {
        lateinit var dispatcher: OnBackPressedDispatcher
        lateinit var state: SheetState
        lateinit var scope: CoroutineScope
        var allowDismiss = false
        var dismissed = 0
        compose.setContent {
            MeloraTheme {
                state = rememberMeloraBottomSheetState { it != SheetValue.Hidden || allowDismiss }
                scope = rememberCoroutineScope()
                MeloraBottomSheet(onDismissRequest = { dismissed++ }, sheetState = state) {
                    val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
                    SideEffect { dispatcher = owner.onBackPressedDispatcher }
                    Box(Modifier.fillMaxSize().testTag(SHEET_CONTENT_TAG))
                }
            }
        }
        compose.awaitStable(SHEET_CONTENT_TAG)
        compose.runOnIdle { scope.launch { state.expand() } }
        compose.runOnIdle {
            assertEquals(SheetValue.Expanded, state.currentValue)
            dispatcher.onBackPressed()
        }
        compose.runOnIdle {
            assertEquals(SheetValue.PartiallyExpanded, state.currentValue)
            dispatcher.onBackPressed()
        }
        compose.runOnIdle {
            assertEquals(SheetValue.PartiallyExpanded, state.currentValue)
            assertEquals(0, dismissed)
            allowDismiss = true
            dispatcher.onBackPressed()
        }
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun windowMovesQuicklyWithoutOvershootOrRetimingItsControls() {
        lateinit var state: SheetState
        lateinit var scope: CoroutineScope
        var controlsUseOriginalMotion = false
        compose.setContent {
            MeloraTheme {
                state = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
                scope = rememberCoroutineScope()
                val original = MaterialTheme.motionScheme
                MeloraBottomSheet(onDismissRequest = {}, sheetState = state) {
                    val contentMotion = MaterialTheme.motionScheme
                    SideEffect { controlsUseOriginalMotion = contentMotion === original }
                    Box(Modifier.fillMaxWidth().height(300.dp).testTag(SHEET_CONTENT_TAG))
                }
            }
        }
        compose.awaitStable(SHEET_CONTENT_TAG)
        compose.runOnIdle { assertTrue(controlsUseOriginalMotion) }
        val clock = compose.mainClock
        val autoAdvance = clock.autoAdvance
        try {
            clock.autoAdvance = false
            // 保持真实 Dialog 挂载，逐帧采样同一个窗口在两个锚点之间的运动。
            fun offset() = compose.runOnUiThread { state.requireOffset() }
            fun sample() = List(20) {
                clock.advanceTimeByFrame()
                offset()
            }
            val expanded = offset()
            compose.runOnUiThread { scope.launch { state.hide() } }
            val exit = sample()
            val hidden = offset()
            assertTrue(hidden > expanded)
            compose.runOnUiThread { scope.launch { state.show() } }
            val enter = sample()
            val travel = hidden - expanded
            for (frames in listOf(exit.map { (it - expanded) / travel }, enter.map { (hidden - it) / travel })) {
                assertTrue("运动中途应可见且已走过近半行程 $frames", frames[5] in 0.4f..0.98f)
                assertTrue("面板不应越过锚点或反向 $frames", frames.zipWithNext().all { (a, b) -> a <= b + 0.0001f })
                assertEquals(1f, frames.last(), 0.0001f)
            }
            assertEquals(expanded, offset(), 0.5f)
        } finally {
            clock.autoAdvance = autoAdvance
        }
    }

    @Test
    fun explicitDismissCallsBackOnceOnlyAfterSheetIsHidden() {
        val mounted = mutableStateOf(true)
        var sheetState: SheetState? = null
        var dismissRequest: SheetDismissRequest? = null
        var callbackCount = 0
        var callbackObservedHidden = false

        compose.setContent {
            TestSheetHost(
                mounted = mounted.value,
                onReady = { state, dismiss ->
                    sheetState = state
                    dismissRequest = dismiss
                },
            )
        }
        compose.awaitStable(SHEET_CONTENT_TAG)

        compose.runOnIdle {
            val state = requireNotNull(sheetState)
            requireNotNull(dismissRequest) {
                "Sheet dismiss action must be captured after composition"
            }.invoke {
                callbackCount++
                callbackObservedHidden = !state.isVisible && state.currentValue == SheetValue.Hidden
                mounted.value = false
            }
        }
        compose.waitForIdle()

        assertEquals(1, callbackCount)
        assertTrue("callback must run after the real sheet reaches Hidden", callbackObservedHidden)
        compose.onNodeWithTag(SHEET_CONTENT_TAG).assertDoesNotExist()
    }

    @Test
    fun repeatedDismissRequestsWhileAnimationIsPausedOnlyCloseOnce() {
        val mounted = mutableStateOf(true)
        var dismissRequest: SheetDismissRequest? = null
        var callbackCount = 0
        val wasAutoAdvance = compose.mainClock.autoAdvance

        try {
            compose.setContent {
                TestSheetHost(
                    mounted = mounted.value,
                    onReady = { _, dismiss -> dismissRequest = dismiss },
                )
            }
            compose.awaitStable(SHEET_CONTENT_TAG)
            compose.mainClock.autoAdvance = false

            compose.runOnIdle {
                val dismiss = requireNotNull(dismissRequest)
                repeat(5) {
                    dismiss {
                        callbackCount++
                        mounted.value = false
                    }
                }
            }

            // The hide animation is held by the Compose clock: the real sheet is still mounted.
            compose.onNodeWithTag(SHEET_CONTENT_TAG).assertExists()
            compose.runOnIdle { assertEquals(0, callbackCount) }

            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()

            assertEquals(1, callbackCount)
            compose.onNodeWithTag(SHEET_CONTENT_TAG).assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = wasAutoAdvance
        }
    }

    @Test
    fun rejectedHiddenTransitionKeepsSheetMountedAndCanBeRetried() {
        val mounted = mutableStateOf(true)
        val allowHidden = mutableStateOf(false)
        var sheetState: SheetState? = null
        var dismissRequest: SheetDismissRequest? = null
        var callbackCount = 0
        var callbackObservedHidden = false

        compose.setContent {
            TestSheetHost(
                mounted = mounted.value,
                confirmValueChange = { target -> target != SheetValue.Hidden || allowHidden.value },
                onReady = { state, dismiss ->
                    sheetState = state
                    dismissRequest = dismiss
                },
            )
        }
        compose.awaitStable(SHEET_CONTENT_TAG)

        compose.runOnIdle {
            requireNotNull(dismissRequest).invoke {
                callbackCount++
                callbackObservedHidden = sheetState?.isVisible == false
                mounted.value = false
            }
        }
        compose.waitForIdle()

        assertEquals("a rejected Hidden transition must not invoke the callback", 0, callbackCount)
        assertTrue("a rejected Hidden transition must not unmount the sheet", mounted.value)
        compose.onNodeWithTag(SHEET_CONTENT_TAG).assertExists()
        compose.runOnIdle {
            assertTrue(requireNotNull(sheetState).isVisible)
            allowHidden.value = true
        }

        compose.runOnIdle {
            requireNotNull(dismissRequest).invoke {
                callbackCount++
                callbackObservedHidden = sheetState?.isVisible == false
                mounted.value = false
            }
        }
        compose.waitForIdle()

        assertEquals(1, callbackCount)
        assertTrue("retry callback must only run after the sheet is hidden", callbackObservedHidden)
        compose.onNodeWithTag(SHEET_CONTENT_TAG).assertDoesNotExist()
    }

    @Test
    fun shortSheetReachesFullScrimWhenBothVisibleAnchorsCoincide() {
        var state: SheetState? = null
        compose.setContent {
            TestSheetHost(
                mounted = true,
                skipPartiallyExpanded = false,
                scrimColor = Color.Red,
                sheetHeightFraction = 0.2f,
                onReady = { sheet, _ -> state = sheet },
            )
        }
        compose.awaitStable(SHEET_CONTENT_TAG)
        val frame = captureScrimFrame(compose.onNode(isDialog()), requireNotNull(state))
        assertTrue(frame.hasPartialAnchor)
        assertTrue(frame.sheetOffsetPx > frame.viewportHeightPx / 2f)
        assertPixelsNear(AndroidColor.RED, frame.pixel, tolerance = 24)
    }

    @Test
    fun tallSheetKeepsHandleAndContentTogetherDuringDrag() = assertTallSheetDrag(glass = false)

    @Test
    fun tallGlassSheetKeepsHandleAndContentTogetherDuringDrag() = assertTallSheetDrag(glass = true)

    private fun assertTallSheetDrag(glass: Boolean) {
        lateinit var state: SheetState
        compose.setContent {
            MeloraTheme {
                val source = if (glass) rememberHazeState() else null
                val sheet = rememberMeloraBottomSheetState(true)
                SideEffect { state = sheet }
                CompositionLocalProvider(
                    LocalGlassBackdrop provides source,
                    LocalComponentBlurMode provides if (glass) ComponentBlurMode.All else ComponentBlurMode.Off,
                ) {
                    Box(Modifier.fillMaxSize().then(if (source == null) Modifier else Modifier.hazeSource(source))) {
                        MeloraBottomSheet(onDismissRequest = {}, sheetState = sheet) {
                            Box(Modifier.fillMaxSize().testTag(SHEET_CONTENT_TAG))
                        }
                    }
                }
            }
        }
        val description = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.bottom_sheet_drag_handle)
        val handle = compose.onNodeWithContentDescription(description)
        val content = compose.onNodeWithTag(SHEET_CONTENT_TAG)
        val root = compose.onNode(isDialog())
        compose.awaitStable(content)
        val (startHandle, startBody) = compose.boundsInSameFrame(handle, content)
        val expanded = compose.runOnIdle { state.requireOffset() }
        val start = Offset(startBody.center.x, startBody.top + startBody.height * 0.12f)
        root.performTouchInput { down(start) }
        try {
            root.performTouchInput {
                repeat(8) { step ->
                    moveTo(start + Offset(0f, startBody.height * 0.025f * (step + 1)), delayMillis = 32)
                }
            }
            compose.waitForIdle()
            val (movedHandle, movedBody) = compose.boundsInSameFrame(handle, content)
            val distance = compose.runOnIdle { state.requireOffset() } - expanded
            assertTrue("下拉时抽屉必须移动", distance > startBody.height * 0.06f)
            assertEquals("把手应跟随抽屉移动", distance, movedHandle.top - startHandle.top, 2f)
            assertEquals("内容应跟随抽屉移动", distance, movedBody.top - startBody.top, 2f)
        } finally {
            root.performTouchInput { cancel() }
        }
    }

    @Test
    fun scrimTracksPhysicalDragAndRetainsCustomTintAtBothExpandedAnchors() {
        val mounted = mutableStateOf(true)
        var sheetState: SheetState? = null

        compose.setContent {
            TestSheetHost(
                mounted = mounted.value,
                skipPartiallyExpanded = false,
                scrimColor = Color.Red,
                sheetHeightFraction = 0.75f,
                onReady = { state, _ -> sheetState = state },
            )
        }
        compose.awaitStable(SHEET_CONTENT_TAG)

        val state = requireNotNull(sheetState)
        val root = compose.onNode(isDialog())
        val viewportHeightPx = root.fetchSemanticsNode().size.height
        compose.runOnIdle {
            assertTrue("the test host must expose both sheet anchors", state.hasPartiallyExpandedState)
            assertEquals(SheetValue.PartiallyExpanded, state.currentValue)
        }
        assertScrimMatchesPhysicalOffset(captureScrimFrame(root, state))

        // Expand with an actual pointer gesture; a viewport-relative panel height keeps the
        // partially-expanded anchor available on both phone and tablet screens.
        compose.onNodeWithTag(SHEET_CONTENT_TAG).performTouchInput {
            val start = center
            val distance = height * 0.7f
            down(start)
            repeat(10) { step ->
                moveTo(
                    Offset(start.x, start.y - distance * (step + 1) / 10f),
                    delayMillis = 40,
                )
            }
            up()
        }
        compose.awaitStable(SHEET_CONTENT_TAG)
        compose.runOnIdle { assertEquals(SheetValue.Expanded, state.currentValue) }
        val expandedFrame = captureScrimFrame(root, state)
        assertScrimMatchesPhysicalOffset(expandedFrame)

        val start = Offset(root.fetchSemanticsNode().size.width / 2f, state.requireOffset() + 100f)
        var pointer = start
        root.performTouchInput { down(start) }
        try {
            fun dragTo(delta: Float): ScrimFrame {
                val from = pointer
                val to = Offset(start.x, start.y + delta)
                root.performTouchInput {
                    repeat(10) { step ->
                        moveTo(from + (to - from) * ((step + 1) / 10f), delayMillis = 40)
                    }
                }
                pointer = to
                // Events are injected on leaving performTouchInput; sample only after drawing.
                compose.waitForIdle()
                return captureScrimFrame(root, state)
            }
            val first = dragTo(viewportHeightPx * 0.48f)
            val farther = dragTo(viewportHeightPx * 0.60f)
            val reversed = dragTo(viewportHeightPx * 0.48f)
            val returned = dragTo(0f)
            assertTrue("drag must move the sheet down", first.sheetOffsetPx > expandedFrame.sheetOffsetPx)
            assertTrue("second sample must be farther down", farther.sheetOffsetPx > first.sheetOffsetPx)
            listOf(first, farther, reversed, returned).forEach(::assertScrimMatchesPhysicalOffset)
            assertTrue("scrim must fade with displacement", green(farther.pixel) > green(first.pixel) + 8)
            assertPixelsNear(first.pixel, reversed.pixel, tolerance = 12)
            assertPixelsNear(expandedFrame.pixel, returned.pixel, tolerance = 12)
        } finally {
            root.performTouchInput { up() }
        }
    }

    @Test
    fun defaultHandleHasALocalizedNameAndRetainsNativeSheetActions() {
        val mounted = mutableStateOf(true)
        var sheetState: SheetState? = null
        var dismissCount = 0
        val handleDescription = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.bottom_sheet_drag_handle)
        assertTrue("the default drag handle must have a readable name", handleDescription.isNotBlank())

        compose.setContent {
            TestSheetHost(
                mounted = mounted.value,
                skipPartiallyExpanded = false,
                sheetHeightFraction = 0.75f,
                onDismissRequest = {
                    dismissCount++
                    mounted.value = false
                },
                onReady = { state, _ -> sheetState = state },
            )
        }
        compose.onNodeWithTag(SHEET_CONTENT_TAG).assertIsDisplayed()

        // 名称来自自定义把手；操作来自 Material 外层，必须合并到同一可读节点。
        val handle = compose.onNodeWithContentDescription(handleDescription)
        handle.assertIsDisplayed().assert(hasClickAction())
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
        compose.runOnIdle { assertEquals(SheetValue.PartiallyExpanded, requireNotNull(sheetState).currentValue) }

        handle.performSemanticsAction(SemanticsActions.Expand)
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(SheetValue.Expanded, requireNotNull(sheetState).currentValue) }
        handle.assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))

        handle.performSemanticsAction(SemanticsActions.Collapse)
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(SheetValue.PartiallyExpanded, requireNotNull(sheetState).currentValue) }
        handle.assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))

        handle.performSemanticsAction(SemanticsActions.Dismiss)
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(SheetValue.Hidden, requireNotNull(sheetState).currentValue)
            assertEquals(1, dismissCount)
        }
        handle.assertDoesNotExist()
        compose.onNodeWithTag(SHEET_CONTENT_TAG).assertDoesNotExist()
    }

    @Test
    fun nativeScrimAccessibilityActionStillDismissesTheSheet() {
        val mounted = mutableStateOf(true)
        var dismissCount = 0

        compose.setContent {
            TestSheetHost(
                mounted = mounted.value,
                onDismissRequest = {
                    dismissCount++
                    mounted.value = false
                },
                onReady = { _, _ -> },
            )
        }
        compose.awaitStable(SHEET_CONTENT_TAG)

        compose.onNode(
            hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription),
            useUnmergedTree = true,
        ).performClick()
        compose.waitForIdle()

        assertEquals(1, dismissCount)
        compose.onNodeWithTag(SHEET_CONTENT_TAG).assertDoesNotExist()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TestSheetHost(
    mounted: Boolean,
    confirmValueChange: (SheetValue) -> Boolean = { true },
    onDismissRequest: () -> Unit = {},
    skipPartiallyExpanded: Boolean = true,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    sheetHeightFraction: Float? = null,
    onReady: (SheetState, SheetDismissRequest) -> Unit,
) {
    MeloraTheme {
        val sheetState = rememberMeloraBottomSheetState(
            skipPartiallyExpanded = skipPartiallyExpanded,
            confirmValueChange = confirmValueChange,
        )
        val dismiss = rememberSheetDismiss(sheetState)
        SideEffect { onReady(sheetState, dismiss) }

        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(Color.White),
        ) {
            val viewportHeight = maxHeight
            if (mounted) {
                MeloraBottomSheet(
                    onDismissRequest = onDismissRequest,
                    sheetState = sheetState,
                    containerColor = Color.White,
                    scrimColor = scrimColor,
                ) {
                    val contentModifier = sheetHeightFraction?.let { fraction ->
                        Modifier.fillMaxWidth().height(viewportHeight * fraction)
                    } ?: Modifier.size(240.dp)
                    Box(contentModifier.testTag(SHEET_CONTENT_TAG))
                }
            }
        }
    }
}

private data class ScrimFrame(
    val pixel: Int,
    val sheetOffsetPx: Float,
    val viewportHeightPx: Float,
    val hasPartialAnchor: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
private fun captureScrimFrame(root: SemanticsNodeInteraction, sheetState: SheetState): ScrimFrame {
    // 从当前Dialog窗口强制重绘并PixelCopy，不能把上一帧全屏截图与新offset混合比较。
    val bitmap: Bitmap = root.captureToImage().asAndroidBitmap()
    return try {
        // 在同一Dialog视口内取样，避开系统栏和面板内容。
        // PixelCopy保留Dialog透明通道；按TestSheetHost真实白底合成后再比较屏幕颜色。
        val pixel = ColorUtils.compositeColors(
            bitmap.getPixel((bitmap.width * 0.1f).toInt(), (bitmap.height * 0.15f).toInt()),
            AndroidColor.WHITE,
        )
        ScrimFrame(
            pixel = pixel,
            sheetOffsetPx = sheetState.requireOffset(),
            viewportHeightPx = bitmap.height.toFloat(),
            hasPartialAnchor = sheetState.hasPartiallyExpandedState,
        )
    } finally {
        bitmap.recycle()
    }
}

private fun assertScrimMatchesPhysicalOffset(frame: ScrimFrame) {
    assertTrue("the pixel test requires the partially-expanded anchor", frame.hasPartialAnchor)
    val progress = ((frame.viewportHeightPx - frame.sheetOffsetPx) / (frame.viewportHeightPx / 2f))
        .coerceIn(0f, 1f)
    val expectedRed = 255
    val expectedGreenBlue = (255f * (1f - progress)).toInt()
    assertChannelNear("red", expectedRed, AndroidColor.red(frame.pixel), tolerance = 24)
    assertChannelNear("green", expectedGreenBlue, AndroidColor.green(frame.pixel), tolerance = 24)
    assertChannelNear("blue", expectedGreenBlue, AndroidColor.blue(frame.pixel), tolerance = 24)
}

private fun assertPixelsNear(expected: Int, actual: Int, tolerance: Int) {
    assertChannelNear("red", AndroidColor.red(expected), AndroidColor.red(actual), tolerance)
    assertChannelNear("green", AndroidColor.green(expected), AndroidColor.green(actual), tolerance)
    assertChannelNear("blue", AndroidColor.blue(expected), AndroidColor.blue(actual), tolerance)
}

private fun assertChannelNear(channel: String, expected: Int, actual: Int, tolerance: Int) {
    assertTrue(
        "$channel channel expected $expected ± $tolerance, was $actual",
        kotlin.math.abs(expected - actual) <= tolerance,
    )
}

private fun green(pixel: Int) = AndroidColor.green(pixel)
