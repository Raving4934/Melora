package com.leyu.melora.playback.local

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMediaScanTasksTest {
    @Test fun leavingTheCallerKeepsScanningAndEnrichmentAliveUntilTheyFinish() = runBlocking {
        val application = taskScope()
        val page = taskScope()
        val owner = LocalMediaScanTaskOwner(application)
        val scanEntered = CompletableDeferred<Unit>()
        val finishScan = CompletableDeferred<Unit>()
        val enrichEntered = CompletableDeferred<Unit>()
        val finishEnrich = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<LocalMediaScanOutcome>()
        try {
            val caller = page.launch {
                owner.request(
                    scan = {
                        scanEntered.complete(Unit)
                        finishScan.await()
                        LocalMediaScanner.ScanResult(3, 0)
                    },
                    enrich = { progress ->
                        progress(1, 3)
                        enrichEntered.complete(Unit)
                        finishEnrich.await()
                        progress(3, 3)
                    },
                    onFinished = { finished.complete(it) },
                )
                awaitCancellation()
            }
            withTimeout(5_000) { scanEntered.await() }
            assertEquals(LocalMediaScanPhase.Scanning, owner.state.value.phase)
            caller.cancelAndJoin()
            page.cancel()

            finishScan.complete(Unit)
            withTimeout(5_000) { enrichEntered.await() }
            assertEquals(LocalMediaScanPhase.Enriching, owner.state.value.phase)
            assertEquals(1, owner.state.value.completed)
            assertEquals(3, owner.state.value.total)
            assertTrue(owner.state.value.running)
            assertFalse(finished.isCompleted)

            finishEnrich.complete(Unit)
            val outcome = withTimeout(5_000) { finished.await() }
            assertEquals(LocalMediaScanner.ScanResult(3, 0), outcome.scanResult)
            assertNull(outcome.failure)
            assertFalse(owner.state.value.running)
        } finally {
            page.cancel()
            application.cancel()
        }
    }

    @Test fun repeatedRefreshesDoNotQueueAndConfigurationChangesKeepOnlyTheLatestRescan() = runBlocking {
        val application = taskScope()
        val owner = LocalMediaScanTaskOwner(application)
        val finishFirst = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val scanned = mutableListOf<String>()
        val reported = mutableListOf<String>()
        var runningPasses = 0
        var maximumPasses = 0
        fun request(label: String, changed: Boolean = false) = owner.request(
            rescanIfRunning = changed,
            scan = {
                assertTrue(owner.state.value.running)
                runningPasses++
                maximumPasses = maxOf(maximumPasses, runningPasses)
                scanned += label
                LocalMediaScanner.ScanResult(1, 0)
            },
            enrich = { progress ->
                try {
                    progress(0, 1)
                    if (label == "original") finishFirst.await()
                    progress(1, 1)
                } finally { runningPasses-- }
            },
            onFinished = {
                reported += label
                finished.complete(Unit)
            },
        )
        try {
            assertTrue(request("original"))
            repeat(5) { assertFalse(request("ordinary-refresh")) }
            assertFalse(owner.state.value.rescanPending)
            assertTrue(request("first-folder-change", changed = true))
            assertTrue(request("latest-folder-change", changed = true))
            assertTrue(owner.state.value.rescanPending)
            assertFalse(finished.isCompleted)

            finishFirst.complete(Unit)
            withTimeout(5_000) { finished.await() }
            assertEquals(listOf("original", "latest-folder-change"), scanned)
            assertEquals(listOf("latest-folder-change"), reported)
            assertEquals(1, maximumPasses)
            assertFalse(owner.state.value.running)
            assertFalse(owner.state.value.rescanPending)
        } finally { application.cancel() }
    }

    @Test fun failuresDistinguishCommittedScanFromFailedScanAndAllowANewRequest() = runBlocking {
        val application = taskScope()
        val owner = LocalMediaScanTaskOwner(application)
        suspend fun run(
            scan: suspend () -> LocalMediaScanner.ScanResult,
            enrich: suspend ((Int, Int) -> Unit) -> Unit,
        ): LocalMediaScanOutcome {
            val finished = CompletableDeferred<LocalMediaScanOutcome>()
            assertTrue(owner.request(scan = scan, enrich = enrich, onFinished = { finished.complete(it) }))
            return withTimeout(5_000) { finished.await() }.also { assertFalse(owner.state.value.running) }
        }
        try {
            val failedScan = IOException("index could not be saved")
            var enrichmentCalls = 0
            val beforeCommit = run(
                scan = { throw failedScan },
                enrich = { enrichmentCalls++ },
            )
            assertNull(beforeCommit.scanResult)
            assertSame(failedScan, beforeCommit.failure)
            assertEquals(0, enrichmentCalls)
            assertTrue(beforeCommit.message.startsWith("扫描失败"))

            val failedEnrichment = IOException("metadata could not be saved")
            val committed = LocalMediaScanner.ScanResult(12, 1)
            val afterCommit = run(
                scan = { committed },
                enrich = { throw failedEnrichment },
            )
            assertEquals(committed, afterCommit.scanResult)
            assertSame(failedEnrichment, afterCommit.failure)
            assertTrue(afterCommit.message.contains(committed.message))
            assertTrue(afterCommit.message.contains("音频信息补全失败"))

            val recovered = run(scan = { committed }, enrich = { enrichmentCalls++ })
            assertNull(recovered.failure)
            assertEquals(committed, recovered.scanResult)
            assertEquals(1, enrichmentCalls)
            assertTrue(application.coroutineContext[Job]!!.isActive)
        } finally { application.cancel() }
    }

    @Test fun cancellingTheOwnedJobClearsPendingWorkWithoutReportingFailureAndCanRestart() = runBlocking {
        val application = taskScope()
        val owner = LocalMediaScanTaskOwner(application)
        val enrichEntered = CompletableDeferred<Unit>()
        var finishedCalls = 0
        var pendingRan = false
        try {
            owner.request(
                scan = { LocalMediaScanner.ScanResult(1, 0) },
                enrich = { enrichEntered.complete(Unit); awaitCancellation() },
                onFinished = { finishedCalls++ },
            )
            withTimeout(5_000) { enrichEntered.await() }
            owner.request(
                rescanIfRunning = true,
                scan = { pendingRan = true; LocalMediaScanner.ScanResult(2, 0) },
                enrich = {},
                onFinished = { finishedCalls++ },
            )
            val job = application.coroutineContext[Job]!!.children.single()
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
            assertFalse(owner.state.value.running)
            assertFalse(owner.state.value.rescanPending)
            assertEquals(0, finishedCalls)
            assertFalse(pendingRan)
            assertTrue(application.coroutineContext[Job]!!.isActive)

            val restarted = CompletableDeferred<LocalMediaScanOutcome>()
            assertTrue(owner.request(
                scan = { LocalMediaScanner.ScanResult(2, 0) },
                enrich = {},
                onFinished = { restarted.complete(it) },
            ))
            assertNull(withTimeout(5_000) { restarted.await() }.failure)
            assertFalse(owner.state.value.running)
        } finally { application.cancel() }
    }

    private fun taskScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
}
