package com.leyu.melora.ui.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaginationTriggerTest {
    private fun viewport(
        scrolling: Boolean = false,
        drag: Int = 0,
        endedDrag: Int = 0,
        count: Int = 36,
        total: Int = 19,
        first: Int = 14,
        offset: Int = 0,
        last: Int = 18,
        enabled: Boolean = true,
        loading: Boolean = false,
        shortKey: Any? = null,
        footerVisible: Boolean = total > 0 && last == total - 1,
    ) = PaginationSnapshot(
        scrolling = scrolling,
        dragGeneration = drag,
        endedDragGeneration = endedDrag,
        enabled = enabled,
        loading = loading,
        contentCount = count,
        totalItems = total,
        firstVisibleItem = first,
        firstVisibleOffset = offset,
        lastRowVisible = footerVisible || last == total - 2,
        footerVisible = footerVisible,
        shortPageKey = shortKey,
    )

    @Test fun restoringAtTheFooterDoesNotCountAsANewScroll() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport()))
        assertFalse(trigger.shouldRequest(viewport()))
    }

    @Test fun anActiveScrollLoadsOnlyWhenItsCurrentFooterIsVisible() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, first = 0, last = 4)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, last = 16)))
        assertTrue(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true)))
    }

    @Test fun aLateDragStartClaimsTheRequestAlreadyMadeByThatScroll() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport()))
        assertTrue(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1, endedDrag = 1)))
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, drag = 2, endedDrag = 1)))
    }

    @Test fun aDragStartArrivingAfterTheStopStillCannotConsumeItsScrollTwice() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport()))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, endedDrag = 1)))
        assertTrue(trigger.shouldRequest(viewport(drag = 2, endedDrag = 1)))
    }

    @Test fun aDragObservedBeforeScrollingConsumesTheBatchOnlyOnce() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport()))
        assertTrue(trigger.shouldRequest(viewport(drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, endedDrag = 1, offset = 12)))
    }

    @Test fun aNewScrollAfterAnEndedDragCanAlsoBeClaimedByItsLateStart() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, endedDrag = 1)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, endedDrag = 1, count = 72, total = 37, last = 18)))
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, drag = 1, endedDrag = 1,
            count = 72, total = 37, first = 32, last = 36)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 2, endedDrag = 1,
            count = 72, total = 37, first = 32, last = 36)))
    }

    @Test fun loadingOrAnExhaustedCatalogCannotStartARequest() {
        assertFalse(PaginationTrigger().shouldRequest(viewport(scrolling = true, loading = true)))
        assertFalse(PaginationTrigger().shouldRequest(viewport(scrolling = true, enabled = false)))
        assertFalse(PaginationTrigger().shouldRequest(viewport(scrolling = true, total = 0, last = -1)))
    }

    @Test fun theSameFlingCanReachAndLoadTheNextContentBatch() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, count = 72, total = 37, last = 18)))
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, count = 72, total = 37, first = 32, last = 36)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, count = 72, total = 37, first = 33, last = 36)))
    }

    @Test fun aLargerContentCountCannotUseThePreviousMeasuredFooter() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1, loading = true)))
        // 数据已追加，但 LazyList 仍报告旧的总行数和旧页脚：不能跳过新页面直接再请求。
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1, count = 72, footerVisible = false)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1,
            count = 72, total = 37, last = 18)))
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, drag = 1,
            count = 72, total = 37, first = 32, last = 36)))
    }

    @Test fun aGridBatchCanChangeWithoutAddingARowButStillNeedsItsNewFooter() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, count = 1, total = 2, first = 0, last = 1)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, count = 2, total = 2,
            first = 0, last = 1, footerVisible = false)))
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, count = 2, total = 2, first = 0, last = 1)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, count = 2, total = 2, first = 0, last = 1)))
    }

    @Test fun theFinalForwardPositionCanArriveTogetherWithScrollStop() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, first = 0, last = 4)))
        assertTrue(trigger.shouldRequest(viewport(scrolling = false)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = false)))
    }

    @Test fun theFooterMayBeMeasuredAfterTheLastForwardOffsetAndStop() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, first = 13, last = 17)))
        assertFalse(trigger.shouldRequest(viewport(first = 14, last = 17)))
        assertTrue(trigger.shouldRequest(viewport()))
        assertFalse(trigger.shouldRequest(viewport()))
    }

    @Test fun aFinishedRequestCannotClaimTheNextSwipeAtTheBoundary() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport(loading = true)))
        assertFalse(trigger.shouldRequest(viewport()))
        assertTrue(trigger.shouldRequest(viewport(drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, endedDrag = 1)))
    }

    @Test fun aLayoutChangeWithoutForwardInputDoesNotRequestAnotherPage() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport(last = 17)))
        assertFalse(trigger.shouldRequest(viewport()))
        assertFalse(trigger.shouldRequest(viewport(first = 13, last = 17)))
        assertFalse(trigger.shouldRequest(viewport(first = 13)))
    }

    @Test fun aPendingLastRowCannotLoadAfterReversingOrChangingBatches() {
        for (next in listOf(viewport(first = 13, last = 17), viewport(count = 72, last = 17),
            viewport(enabled = false, last = 17), viewport(total = 20, last = 18))) {
            val trigger = PaginationTrigger()
            assertFalse(trigger.shouldRequest(viewport(scrolling = true, first = 13, last = 17)))
            assertFalse(trigger.shouldRequest(viewport(last = 17)))
            assertFalse(trigger.shouldRequest(next))
            assertFalse(trigger.shouldRequest(next.copy(enabled = true, footerVisible = true)))
        }
    }

    @Test fun stoppingAfterAPrefetchCannotRequestTheSameBatchTwice() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, offset = 10)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = false, offset = 18)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = false, offset = 18, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = false, offset = 18)))
    }

    @Test fun aNewDragAtTheBoundarySurvivesConflatedScrollFlags() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport()))
        assertTrue(trigger.shouldRequest(viewport(drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1)))
        assertTrue(trigger.shouldRequest(viewport(drag = 2)))
        assertFalse(trigger.shouldRequest(viewport(drag = 2)))
    }

    @Test fun aNewDragDuringAnUninterruptedFlingCanRetryAnUnchangedBatch() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1, endedDrag = 1)))
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, drag = 2, endedDrag = 1)))
    }

    @Test fun dragsWhileTheCurrentBatchIsLoadingDoNotQueueFailureRetries() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 2, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(drag = 2, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(drag = 2)))
        assertTrue(trigger.shouldRequest(viewport(drag = 3)))
    }

    @Test fun aBusyLateStartDoesNotQueueAFailedNonTouchRequestAgain() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, endedDrag = 1)))
        assertTrue(trigger.shouldRequest(viewport(drag = 2, endedDrag = 1)))
    }

    @Test fun anUnconsumedScrollWaitsForTheBusyCatalogAndRunsOnce() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport(loading = true, first = 0, last = 4)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, loading = true)))
        assertTrue(trigger.shouldRequest(viewport(drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1)))
    }

    @Test fun leavingTheEndDropsAnUnconsumedBusyIntent() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, loading = true, first = 0, last = 4)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, first = 0, last = 4)))
    }

    @Test fun addingLayoutHeadersDoesNotCreateANewContentBatch() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, total = 20, first = 15, last = 19)))
    }

    @Test fun aNonTouchScrollCanRetryAfterLeavingTheFooterAndReturning() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport()))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, first = 8, last = 12)))
        assertTrue(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport()))
    }

    @Test fun shortPagesFillOncePerContentBatchEvenWhenTheGridRowCountIsUnchanged() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(count = 1, total = 2, first = 0, last = 1, shortKey = 1)))
        assertFalse(trigger.shouldRequest(viewport(count = 1, total = 2, first = 0, last = 1, shortKey = 1)))
        assertFalse(trigger.shouldRequest(viewport(count = 1, total = 2, first = 0, last = 1, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(count = 1, total = 2, first = 0, last = 1, shortKey = 1)))
        assertTrue(trigger.shouldRequest(viewport(count = 2, total = 2, first = 0, last = 1, shortKey = 2)))
        assertFalse(trigger.shouldRequest(viewport(count = 14, total = 8, first = 0, last = 2)))
    }

    @Test fun aRepeatedShortPageWaitsForAnotherExplicitDrag() {
        val trigger = PaginationTrigger()
        val shortPage = viewport(count = 2, total = 2, first = 0, last = 1, shortKey = 2)
        assertTrue(trigger.shouldRequest(shortPage))
        assertFalse(trigger.shouldRequest(shortPage.copy(loading = true, shortPageKey = null)))
        assertFalse(trigger.shouldRequest(shortPage))
        assertTrue(trigger.shouldRequest(shortPage.copy(dragGeneration = 1)))
        assertFalse(trigger.shouldRequest(shortPage.copy(dragGeneration = 1)))
    }

    @Test fun aShortPageWithPullToRefreshDoesNotTreatDragAsAnotherPageRequest() {
        val trigger = PaginationTrigger(retryShortPageOnDrag = false)
        val shortPage = viewport(count = 2, total = 2, first = 0, last = 1, shortKey = 2)
        assertTrue(trigger.shouldRequest(shortPage))
        assertFalse(trigger.shouldRequest(shortPage.copy(scrolling = true, dragGeneration = 1)))
        assertFalse(trigger.shouldRequest(shortPage.copy(dragGeneration = 1, endedDragGeneration = 1)))
        assertTrue(trigger.shouldRequest(shortPage.copy(shortPageKey = 3)))
    }

    @Test fun shortPageFillingAlsoRequiresTheMeasuredFooterForThatBatch() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(count = 1, total = 2, first = 0, last = 1, shortKey = 1)))
        assertFalse(trigger.shouldRequest(viewport(count = 2, total = 2, first = 0, last = 1,
            shortKey = 2, footerVisible = false)))
        assertTrue(trigger.shouldRequest(viewport(count = 2, total = 2, first = 0, last = 1, shortKey = 2)))
    }
}
