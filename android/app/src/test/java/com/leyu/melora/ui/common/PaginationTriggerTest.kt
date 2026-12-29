package com.leyu.melora.ui.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaginationTriggerTest {
    private fun viewport(
        scrolling: Boolean = false,
        drag: Int = 0,
        retryOnly: Boolean = false,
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
        scrollingForward = scrolling,
        upwardSwipe = drag,
        retryOnly = retryOnly,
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

    @Test fun anErrorCannotReuseTheFlingOrViewportFillThatReachedIt() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, loading = true)))
        val failed = viewport(drag = 1, retryOnly = true, shortKey = "failed")
        assertFalse(trigger.shouldRequest(failed.copy(scrollingForward = true)))
        assertFalse(trigger.shouldRequest(failed))
        assertTrue(trigger.shouldRequest(failed.copy(upwardSwipe = 2)))
        assertFalse(trigger.shouldRequest(failed.copy(upwardSwipe = 2, scrollingForward = true)))
    }

    @Test fun aSwipeCanReachAnErrorFooterAfterStartingFarFromIt() {
        val trigger = PaginationTrigger()
        val start = viewport(first = 0, last = 5, retryOnly = true)
        assertFalse(trigger.shouldRequest(start))
        assertFalse(trigger.shouldRequest(start.copy(upwardSwipe = 1)))
        assertTrue(trigger.shouldRequest(viewport(drag = 1, retryOnly = true)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, retryOnly = true)))
    }

    @Test fun aDragObservedBeforeScrollingConsumesTheBatchOnlyOnce() {
        val trigger = PaginationTrigger()
        assertFalse(trigger.shouldRequest(viewport()))
        assertTrue(trigger.shouldRequest(viewport(drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1, offset = 12)))
    }

    @Test fun aFailedPageCannotQueueAnExtraRetryFromAnInFlightSwipe() {
        val trigger = PaginationTrigger()
        val failed = viewport(retryOnly = true)
        assertFalse(trigger.shouldRequest(failed))
        assertTrue(trigger.shouldRequest(failed.copy(upwardSwipe = 1)))
        assertFalse(trigger.shouldRequest(failed.copy(upwardSwipe = 2, loading = true)))
        assertFalse(trigger.shouldRequest(failed.copy(upwardSwipe = 2)))
        assertTrue(trigger.shouldRequest(failed.copy(upwardSwipe = 3)))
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
        assertFalse(trigger.shouldRequest(viewport(drag = 1)))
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
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1)))
        assertTrue(trigger.shouldRequest(viewport(scrolling = true, drag = 2)))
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

    @Test fun aSwipeWhileANonTouchRequestIsBusyCannotRetryIt() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(scrolling = true)))
        assertFalse(trigger.shouldRequest(viewport(scrolling = true, drag = 1, loading = true)))
        assertFalse(trigger.shouldRequest(viewport(drag = 1)))
        assertTrue(trigger.shouldRequest(viewport(drag = 2)))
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
        assertTrue(trigger.shouldRequest(shortPage.copy(upwardSwipe = 1)))
        assertFalse(trigger.shouldRequest(shortPage.copy(upwardSwipe = 1)))
    }

    @Test fun anEmptyPageAtTheSkipLimitRequiresANewUpwardSwipe() {
        val trigger = PaginationTrigger()
        val empty = viewport(count = 0, total = 1, first = 0, last = 0, shortKey = "page4", retryOnly = true)
        assertFalse(trigger.shouldRequest(empty))
        assertTrue(trigger.shouldRequest(empty.copy(upwardSwipe = 1)))
        assertFalse(trigger.shouldRequest(empty.copy(upwardSwipe = 1, shortPageKey = "page8")))
        assertTrue(trigger.shouldRequest(empty.copy(upwardSwipe = 2, shortPageKey = "page8")))
    }

    @Test fun shortPageFillingAlsoRequiresTheMeasuredFooterForThatBatch() {
        val trigger = PaginationTrigger()
        assertTrue(trigger.shouldRequest(viewport(count = 1, total = 2, first = 0, last = 1, shortKey = 1)))
        assertFalse(trigger.shouldRequest(viewport(count = 2, total = 2, first = 0, last = 1,
            shortKey = 2, footerVisible = false)))
        assertTrue(trigger.shouldRequest(viewport(count = 2, total = 2, first = 0, last = 1, shortKey = 2)))
    }
}
