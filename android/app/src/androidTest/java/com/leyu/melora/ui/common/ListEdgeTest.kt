package com.leyu.melora.ui.common

import android.animation.ValueAnimator
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.ui.theme.MeloraAppearance
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ListEdgeTest {
    @get:Rule val compose = createComposeRule()
    private val ticks = mutableListOf<HapticFeedbackType>()
    private val feedback = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            ticks += hapticFeedbackType
        }
    }
    private val list get() = compose.onNodeWithTag("list")
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val beats get() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
    private fun row() = compose.onNodeWithTag("row-2").fetchSemanticsNode().boundsInRoot
    private fun assertPull(distance: Float, dp: Float) {
        if (ValueAnimator.areAnimatorsEnabled()) {
            assertTrue("回弹位移 ${distance / dp}dp", distance in 2f * dp..24f * dp)
        } else {
            assertEquals("系统动画关闭时列表应停在边界", 0f, distance, 1f)
        }
    }

    // 只比视口高 35dp，反向拖动一次就可以从上边界跨到下边界。
    private fun show(
        count: Int,
        pullToRefresh: Boolean = false,
        refreshing: () -> Boolean = { false },
        onRefresh: () -> Unit = {},
        hasMore: () -> Boolean = { false },
        player: Boolean = false,
        onClick: () -> Unit = {},
    ) {
        compose.setContent {
            val state = rememberLazyListState()
            CompositionLocalProvider(LocalListEdgeEnabled provides !player, LocalHapticFeedback provides feedback) {
                PullRefreshContainer(state, pullToRefresh, refreshing = refreshing(), onRefresh = onRefresh, modifier = Modifier.size(240.dp, 265.dp)) {
                    LazyColumn(
                        state = state,
                        modifier = Modifier.testTag("list"),
                        overscrollEffect = rememberListEdgeEffect(hasMore = hasMore()),
                    ) {
                        items(count) { Box(Modifier.size(240.dp, 50.dp).testTag("row-$it").clickable(onClick = onClick)) }
                    }
                }
            }
        }
    }

    @Test fun nonScrollableContentStaysStillInBothDirections() {
        show(4)
        val initial = row()
        list.performTouchInput { down(center); moveBy(Offset(0f, initial.height)) }
        assertEquals(initial, row())
        list.performTouchInput { moveBy(Offset(0f, -initial.height * 2)) }
        assertEquals(initial, row())
        list.performTouchInput { up() }
    }

    @Test fun intentionalPullTicksOnceAndRefreshesOnlyOnRelease() {
        var refreshes = 0
        show(6, pullToRefresh = true, onRefresh = { refreshes++ })
        val initial = row()
        list.performTouchInput {
            down(Offset(center.x, 1f))
            repeat(10) { moveBy(Offset(0f, height * 0.095f)) }
        }
        val gap = row().top - initial.top
        assertEquals(if (ValueAnimator.areAnimatorsEnabled()) 48f * initial.height / 50f else 0f, gap, 1f)
        beats.assertContentDescriptionEquals(context.getString(R.string.refresh_release))
            .assertRangeInfoEquals(ProgressBarRangeInfo(1f, 0f..1f))
        assertEquals(0, refreshes)
        assertEquals(listOf(HapticFeedbackType.TextHandleMove), ticks)
        list.performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, refreshes) }
        // 处理函数未进入刷新态时，归位后不能残留忙态或空隙。
        beats.assertDoesNotExist()
        assertEquals(initial.top, row().top, 1f)
        list.performTouchInput { down(center); moveBy(Offset(0f, -initial.height * 2)) }
        val pulled = row().top
        list.performTouchInput { advanceEventTime(160); up() }
        assertPull(row().top - pulled, initial.height / 50f)
        assertEquals(1, refreshes)
    }

    @Test fun returningFromMidListOnlyBouncesUntilTheNextDownAtTop() {
        var refreshes = 0
        show(6, pullToRefresh = true, onRefresh = { refreshes++ })
        val initial = row()
        list.performTouchInput {
            down(center)
            moveBy(Offset(0f, -initial.height * .55f))
            advanceEventTime(200)
            up()
        }
        assertTrue(row().top < initial.top)
        list.performTouchInput {
            down(Offset(center.x, 1f))
            repeat(12) { moveBy(Offset(0f, height * .08f), 10) }
        }
        assertPull(row().top - initial.top, initial.height / 50f)
        list.performTouchInput { up() }
        assertEquals(initial.top, row().top, 1f)
        assertTrue(ticks.isEmpty())
        assertEquals(0, refreshes)
        list.performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    @Test fun refreshStartsWithoutSnappingAndCannotBeRepeatedWhileBusy() {
        var calls = 0
        val busy = mutableStateOf(false)
        show(6, pullToRefresh = true, refreshing = { busy.value }, onRefresh = {
            calls++
            busy.value = true
        })
        val initial = row()
        list.performTouchInput {
            down(Offset(center.x, 1f))
            repeat(10) { moveBy(Offset(0f, height * .095f)) }
        }
        compose.mainClock.autoAdvance = false
        try {
            list.performTouchInput { advanceEventTime(160); up() }
            compose.mainClock.advanceTimeBy(64)
            val gap = (row().top - initial.top) * 50f / initial.height
            if (ValueAnimator.areAnimatorsEnabled()) assertTrue("归位期间留白 ${gap}dp", gap in 38f..48.5f)
            else assertEquals(0f, gap, 1f)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        beats.assertContentDescriptionEquals(context.getString(R.string.refresh_busy))
            .assertRangeInfoEquals(ProgressBarRangeInfo.Indeterminate)
        if (ValueAnimator.areAnimatorsEnabled()) {
            assertEquals(38f * initial.height / 50f, row().top - initial.top, 1f)
            val first = compose.onNodeWithTag("row-0").fetchSemanticsNode().boundsInRoot
            assertTrue(beats.fetchSemanticsNode().boundsInRoot.bottom <= first.top)
        }
        list.performTouchInput { swipeDown() }
        compose.runOnIdle {
            assertEquals(1, calls)
            assertEquals(1, ticks.size)
            busy.value = false
        }
        beats.assertDoesNotExist()
        assertEquals(initial.top, row().top, 1f)
    }

    @Test fun scrollingAwayHidesBeatsUntilReturningToTop() {
        show(40, pullToRefresh = true, refreshing = { true })
        beats.assertIsDisplayed()
        list.performTouchInput {
            down(center)
            moveBy(Offset(0f, -height * .4f))
            advanceEventTime(160)
            up()
        }
        beats.assertDoesNotExist()
        list.performScrollToIndex(0)
        beats.assertIsDisplayed()
    }

    @Test fun fastRefreshWithChangingPaginationReturnsFromTheCurrentOffset() = checkFastRefresh(20)

    @Test fun shortListAndBeatsMoveTogetherDuringRefresh() = checkFastRefresh(4)

    private fun checkFastRefresh(count: Int) {
        val busy = mutableStateOf(false)
        var calls = 0
        show(count, pullToRefresh = true, refreshing = { busy.value }, onRefresh = {
            calls++
            busy.value = true
        }, hasMore = { busy.value })
        val initial = row()
        fun gapDp() = (row().top - initial.top) * 50f / initial.height
        list.performTouchInput {
            down(Offset(center.x, 1f))
            repeat(10) { moveBy(Offset(0f, height * .095f)) }
        }
        val motion = ValueAnimator.areAnimatorsEnabled()
        assertEquals("拖动时首行应跟随指示器让出空间", if (motion) 48f else 0f, gapDp(), .6f)
        compose.mainClock.autoAdvance = false
        try {
            list.performTouchInput { up() }
            compose.mainClock.advanceTimeBy(48)
            val pending = gapDp()
            if (motion) assertTrue("开始刷新跳到 ${pending}dp", pending in 37.5f..48.5f)
            compose.runOnIdle {
                assertEquals(1, calls)
                busy.value = false
            }
            compose.mainClock.advanceTimeBy(64)
            val returning = gapDp()
            if (motion) assertTrue("刷新结束跳到 ${returning}dp", returning > 0f && returning < pending)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        assertEquals(0f, gapDp(), .6f)
        beats.assertDoesNotExist()
    }

    @Test fun inkModeCanRefreshOneScreenWithoutMovingContent() {
        val previous = MeloraAppearance.isEInk
        var calls = 0
        try {
            MeloraAppearance.isEInk = true
            show(5, pullToRefresh = true, onRefresh = { calls++ })
            val initial = row()
            list.performTouchInput {
                down(Offset(center.x, 1f))
                repeat(10) { moveBy(Offset(0f, height * .095f)) }
            }
            assertEquals(initial, row())
            beats.assertContentDescriptionEquals(context.getString(R.string.refresh_release))
            assertTrue(beats.fetchSemanticsNode().boundsInRoot.height <= initial.height * 8f / 50f + 1f)
            list.performTouchInput { up() }
            compose.runOnIdle { assertEquals(1, calls) }
        } finally {
            compose.runOnIdle { MeloraAppearance.isEInk = previous }
        }
    }

    @Test fun upwardStartThenDownwardReversalNeverArmsRefresh() {
        var refreshes = 0
        show(6, pullToRefresh = true, onRefresh = { refreshes++ })
        list.performTouchInput {
            down(Offset(center.x, height * .15f))
            moveBy(Offset(0f, -height * .14f))
            repeat(12) { moveBy(Offset(0f, height * .08f)) }
            up()
        }
        compose.runOnIdle {
            assertEquals(0, refreshes)
            assertTrue(ticks.isEmpty())
        }
    }

    @Test fun inkModeScrollablePullCountsEachStepOnceAndReversesIntoScrolling() {
        val previous = MeloraAppearance.isEInk
        var refreshes = 0
        try {
            MeloraAppearance.isEInk = true
            show(20, pullToRefresh = true, onRefresh = { refreshes++ })
            val initial = row()
            val dp = initial.height / 50f
            list.performTouchInput {
                down(Offset(center.x, 1f))
                moveBy(Offset(0f, 60f * dp))
                moveBy(Offset(0f, 114f * dp))
            }
            assertEquals(initial, row())
            beats.assertContentDescriptionEquals(context.getString(R.string.refresh_pull))
            list.performTouchInput {
                moveBy(Offset(0f, -20f * dp))
                advanceEventTime(160)
                up()
            }
            assertEquals(initial.top - 20f * dp, row().top, 2f)
            beats.assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(0, refreshes)
                assertTrue(ticks.isEmpty())
            }
        } finally {
            compose.runOnIdle { MeloraAppearance.isEInk = previous }
        }
    }

    @Test fun lightPullKeepsBeatsHiddenAndReversingAnArmedPullCancelsRefresh() {
        var refreshes = 0
        show(6, pullToRefresh = true, onRefresh = { refreshes++ })
        val initial = row()
        list.performTouchInput {
            down(Offset(center.x, 1f))
            repeat(3) { moveBy(Offset(0f, height * .05f)) }
        }
        assertPull(row().top - initial.top, initial.height / 50f)
        beats.assertDoesNotExist()
        list.performTouchInput { repeat(4) { moveBy(Offset(0f, height * .08f)) } }
        beats.assertContentDescriptionEquals(context.getString(R.string.refresh_pull))
        list.performTouchInput { repeat(6) { moveBy(Offset(0f, height * .08f)) } }
        beats.assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, ticks.size) }
        list.performTouchInput {
            repeat(5) { moveBy(Offset(0f, -height * .07f)) }
            up()
        }
        compose.runOnIdle {
            assertEquals(0, refreshes)
            assertEquals(1, ticks.size)
        }
    }

    @Test fun cancelledGestureDoesNotRefreshEvenPastThreshold() {
        var refreshes = 0
        show(6, pullToRefresh = true, onRefresh = { refreshes++ })
        list.performTouchInput {
            down(Offset(center.x, 1f))
            repeat(12) { moveBy(Offset(0f, height * .08f)) }
        }
        compose.runOnIdle { assertEquals(1, ticks.size) }
        list.performTouchInput { cancel() }
        compose.runOnIdle { assertEquals(0, refreshes) }
    }

    @Test fun pullingDownThenDraggingBackUpRetractsSmoothlyWithoutOvershootingList() {
        var refreshes = 0
        show(20, pullToRefresh = true, onRefresh = { refreshes++ })
        val initial = row()
        list.performTouchInput {
            down(Offset(center.x, 1f))
            repeat(10) { moveBy(Offset(0f, height * 0.095f)) }
        }
        val pulledTop = row().top
        if (ValueAnimator.areAnimatorsEnabled()) {
            assertEquals(48f * initial.height / 50f, pulledTop - initial.top, 1f)
            // 先反向拖动 20dp：留白应 1:1 跟随退回到约 28dp，列表自身不得提前滚上去。
            val retractPx = 20f * initial.height / 50f
            list.performTouchInput { moveBy(Offset(0f, -retractPx)) }
            assertEquals(pulledTop - retractPx, row().top, 2f)
            // 继续拖回超过剩余留白后再多上滑 20dp：回到原点后才把多余位移交给列表滚动。
            val totalUpFromPulled = 68f * initial.height / 50f
            val extraUpPx = totalUpFromPulled - retractPx
            list.performTouchInput { repeat(4) { moveBy(Offset(0f, -extraUpPx / 4f)) } }
            val afterUp = row().top
            assertTrue("上滑归零后列表应平稳接管滚动而非猛冲: initial=${initial.top}, afterUp=$afterUp",
                afterUp in (initial.top - 28f * initial.height / 50f)..initial.top)
            list.performTouchInput { up() }
            assertEquals("仅滚动20dp时，不应把收回留白的速度交给列表", afterUp, row().top, 2f)
        } else {
            list.performTouchInput {
                moveBy(Offset(0f, -initial.height))
                advanceEventTime(160)
                up()
            }
        }
        compose.runOnIdle { assertEquals(0, refreshes) }
    }

    @Test fun sidewaysStartThenLongDownwardDragDoesNotRefresh() {
        var refreshes = 0
        show(6, pullToRefresh = true, onRefresh = { refreshes++ })
        list.performTouchInput {
            down(Offset(center.x, 1f))
            moveBy(Offset(width * .3f, height * .03f))
            repeat(11) { moveBy(Offset(0f, height * .08f)) }
            up()
        }
        compose.runOnIdle {
            assertEquals(0, refreshes)
            assertTrue(ticks.isEmpty())
        }
    }

    @Test fun onlyTheLastPageCanBounceAtTheBottom() {
        val more = mutableStateOf(true)
        show(6, hasMore = { more.value })
        val rowHeight = row().height
        list.performTouchInput { down(center); moveBy(Offset(0f, -rowHeight * 2)) }
        val end = row().top
        list.performTouchInput { advanceEventTime(160); up() }
        assertEquals(end, row().top, 1f)
        compose.runOnIdle { more.value = false }
        list.performTouchInput { down(center); moveBy(Offset(0f, -rowHeight)) }
        assertPull(end - row().top, rowHeight / 50f)
        list.performTouchInput { advanceEventTime(160); up() }
        assertEquals(end, row().top, 1f)
    }

    @Test fun playerDetailLeavesDownwardDragToItsParent() {
        show(6, player = true)
        val initial = row()
        list.performTouchInput { down(center); moveBy(Offset(0f, initial.height)) }
        assertEquals(initial, row())
        list.performTouchInput { up() }
    }

    @Test fun shortScrollReversesImmediatelyAndSettlesAtBothEdgesWithoutStretching() {
        show(6)
        val initial = row()
        val dp = initial.height / 50f
        // 每行单独对齐到像素，按实测高度计算可滚动距离。
        val bottom = initial.top - (6 * initial.height - list.fetchSemanticsNode().boundsInRoot.height)
        list.performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(0f, 12f * dp)) }
        }
        val pulled = row()
        assertEquals(initial.height, pulled.height, 1f)
        assertPull(pulled.top - initial.top, dp)
        list.performTouchInput { moveBy(Offset(0f, -32f * dp)) }
        assertTrue(row().top < initial.top)
        list.performTouchInput { repeat(8) { moveBy(Offset(0f, -16f * dp)) } }
        assertPull(bottom - row().top, dp)
        list.performTouchInput { advanceEventTime(160); up() }
        assertEquals(bottom, row().top, 1f)
        list.performTouchInput { swipeDown() }
        assertEquals(initial.top, row().top, 1f)
    }

    @Test fun tappingDuringReturnOpensTheRowOnTheFirstTry() {
        var clicks = 0
        show(6) { clicks++ }
        val initial = row()
        list.performTouchInput { down(center); moveBy(Offset(0f, initial.height * 2)) }
        assertPull(row().top - initial.top, initial.height / 50f)
        compose.mainClock.autoAdvance = false
        try {
            list.performTouchInput { advanceEventTime(160); up() }
            compose.mainClock.advanceTimeBy(64)
            assertPull(row().top - initial.top, initial.height / 50f)
            compose.onNodeWithTag("row-2").performTouchInput { click() }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.runOnIdle { assertEquals(1, clicks) }
        assertEquals(initial.top, row().top, 1f)
    }

    @Test fun longListScrollsNormallyAndInkModeKeepsAHardStop() {
        val previous = MeloraAppearance.isEInk
        try {
            MeloraAppearance.isEInk = true
            show(40)
            val initial = row()
            list.performTouchInput { down(center); moveBy(Offset(0f, initial.height)) }
            assertEquals(initial, row())
            list.performTouchInput { up() }
            compose.runOnIdle { MeloraAppearance.isEInk = false }
            list.performTouchInput { down(center); moveBy(Offset(0f, -initial.height)) }
            val moved = row().top
            list.performTouchInput { moveBy(Offset(0f, -initial.height / 2)) }
            assertEquals(moved - initial.height / 2, row().top, 1f)
            list.performTouchInput { advanceEventTime(160); up() }
        } finally {
            compose.runOnIdle { MeloraAppearance.isEInk = previous }
        }
    }
}
