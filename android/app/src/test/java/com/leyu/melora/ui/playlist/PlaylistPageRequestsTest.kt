package com.leyu.melora.ui.playlist

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaylistPageRequestsTest {
    @Test fun queuedMoreWaitsForInitialOrRefreshAndCoalescesRepeatedRequests() = runBlocking {
        for (kind in listOf(PlaylistLoad.Initial, PlaylistLoad.Refresh)) {
            val requests = PlaylistPageRequests()
            val response = CompletableDeferred<Unit>()
            val refresh = async(start = CoroutineStart.UNDISPATCHED) {
                val request = checkNotNull(requests.begin(kind))
                try { response.await() } finally { requests.finish(request) }
            }
            repeat(3) { requests.requestMore() }
            assertTrue(requests.pendingMore)
            assertNull(requests.readyMore)
            assertNull(requests.begin(PlaylistLoad.More))
            assertNull(requests.begin(PlaylistLoad.Refresh))
            assertTrue(requests.pendingMore)

            response.complete(Unit)
            refresh.await()
            val queued = checkNotNull(requests.readyMore)
            requests.requestMore()
            assertSame(queued, requests.readyMore)
            val more = checkNotNull(requests.begin(PlaylistLoad.More))
            assertSame(queued, more)
            assertFalse(requests.pendingMore)
            assertNull(requests.readyMore)
            requests.finish(more)
            assertNull(requests.active)
            assertNull(requests.readyMore)
        }
    }

    @Test fun aNewIdleRequestHasANewIdentityEvenWithoutObservingTheConsumedState() {
        val requests = PlaylistPageRequests()
        requests.requestMore()
        val firstIntent = checkNotNull(requests.readyMore)
        val first = checkNotNull(requests.begin(PlaylistLoad.More))
        requests.finish(first)

        requests.requestMore()
        val secondIntent = checkNotNull(requests.readyMore)
        assertNotSame(firstIntent, secondIntent)
        assertSame(secondIntent, requests.begin(PlaylistLoad.More))
    }

    @Test fun inFlightMoreCannotBeResetByPullRefresh() {
        val requests = PlaylistPageRequests()
        val more = checkNotNull(requests.begin(PlaylistLoad.More))
        repeat(3) { requests.requestMore() }
        assertFalse(requests.pendingMore)
        assertNull(requests.readyMore)
        assertNull(requests.begin(PlaylistLoad.Refresh))
        assertNull(requests.begin(PlaylistLoad.Initial))
        assertTrue(requests.isCurrent(more))
        requests.finish(more)
        assertNull(requests.readyMore)
        assertNotNull(requests.begin(PlaylistLoad.Refresh))
    }

    @Test fun cancelledRequestReleasesTheOnlyLoadingState() = runBlocking {
        val requests = PlaylistPageRequests()
        val response = CompletableDeferred<Unit>()
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            val request = checkNotNull(requests.begin(PlaylistLoad.Refresh))
            try { response.await() } finally { requests.finish(request) }
        }
        requests.requestMore()
        job.cancelAndJoin()
        assertNull(requests.active)
        val pending = checkNotNull(requests.readyMore)
        assertSame(pending, requests.begin(PlaylistLoad.More))
        assertFalse(requests.pendingMore)
    }

    @Test fun cancelledMoreDoesNotReplayItsConsumedIntent() = runBlocking {
        val requests = PlaylistPageRequests()
        val response = CompletableDeferred<Unit>()
        requests.requestMore()
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            val request = checkNotNull(requests.begin(PlaylistLoad.More))
            try { response.await() } finally { requests.finish(request) }
        }
        requests.requestMore()
        job.cancelAndJoin()
        assertNull(requests.active)
        assertFalse(requests.pendingMore)
        assertNull(requests.readyMore)

        requests.requestMore()
        assertNotNull(requests.readyMore)
    }

    @Test fun oldFinallyCannotReleaseANewerRequest() {
        val requests = PlaylistPageRequests()
        val old = checkNotNull(requests.begin(PlaylistLoad.More))
        requests.finish(old)
        val current = checkNotNull(requests.begin(PlaylistLoad.Refresh))
        requests.requestMore()
        requests.finish(old)
        assertFalse(requests.isCurrent(old))
        assertTrue(requests.isCurrent(current))
        assertTrue(requests.pendingMore)
        assertNull(requests.readyMore)
    }

    @Test fun leavingFilterRevokesOldResponseAndCannotBeReopened() {
        val requests = PlaylistPageRequests()
        val old = checkNotNull(requests.begin(PlaylistLoad.Initial))
        requests.requestMore()
        requests.close()
        assertFalse(requests.isCurrent(old))
        assertFalse(requests.pendingMore)
        assertNull(requests.readyMore)
        requests.requestMore()
        assertFalse(requests.pendingMore)
        assertNull(requests.begin(PlaylistLoad.Initial))
        assertNull(requests.begin(PlaylistLoad.More))
        val newFilter = PlaylistPageRequests()
        val current = checkNotNull(newFilter.begin(PlaylistLoad.Initial))
        requests.finish(old)
        assertTrue(newFilter.isCurrent(current))
    }
}
