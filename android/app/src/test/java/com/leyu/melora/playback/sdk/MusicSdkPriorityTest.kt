package com.leyu.melora.playback.sdk

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MusicSdkPriorityTest {
    @Test
    fun highPriorityWinsWhenBothQueuesContainWork() = runBlocking {
        val high = Channel<String>(Channel.UNLIMITED)
        val low = Channel<String>(Channel.UNLIMITED)
        low.send("prefetch")
        high.send("interactive")

        assertEquals("interactive", receivePriority(high, low))
        assertEquals("prefetch", receivePriority(high, low))
    }

    @Test
    fun loadBalancerDistributesConcurrentReservationsEvenly() {
        val balancer = SlotLoadBalancer(3)
        val workers = Executors.newFixedThreadPool(8)
        val done = CountDownLatch(300)
        try {
            repeat(300) {
                workers.execute {
                    balancer.reserve()
                    done.countDown()
                }
            }
            check(done.await(2, TimeUnit.SECONDS)) { "reservations did not finish" }

            assertEquals(listOf(100, 100, 100), balancer.snapshot())
        } finally {
            workers.shutdownNow()
        }
    }

    @Test
    fun releasedSlotBecomesAvailableAgain() {
        val balancer = SlotLoadBalancer(3)
        assertEquals(listOf(0, 1, 2, 0), List(4) { balancer.reserve() })

        balancer.release(2)

        assertEquals(2, balancer.reserve())
    }

    @Test
    fun reservationsAvoidCoolingSlotsAndReuseRecoveredSlots() {
        val balancer = SlotLoadBalancer(3)
        assertEquals(1, balancer.reserve { it != 0 })
        assertEquals(2, balancer.reserve { it != 0 })
        assertEquals(-1, balancer.reserve { false })
        assertEquals(listOf(0, 1, 1), balancer.snapshot())

        assertEquals(0, balancer.reserve())
    }

    @Test
    fun interactiveReservationsIgnoreQueuedBackgroundAndAccountForEarlierInteractiveWork() {
        val balancer = SlotLoadBalancer(3)
        repeat(5) { balancer.reserve() }
        balancer.setBackgroundBlockingForeground(2, true)
        assertEquals(listOf(2, 2, 1), balancer.snapshot())

        assertEquals(0, balancer.reserve(background = false))
        assertEquals(1, balancer.reserve(background = false))
        assertEquals(2, balancer.reserve(background = false))
        balancer.release(0, background = false)
        assertEquals(0, balancer.reserve(background = false))
    }

    @Test
    fun slowBackgroundUsesAllThreeSlotsAndYieldsToInteractiveRequest() = withPool(3) { pool ->
        val started = Channel<Int>(Channel.UNLIMITED)
        val release = CompletableDeferred<Unit>()
        val backgrounds = List(3) { index ->
            pool.submit(background = true) {
                started.send(index)
                release.await()
                "background-$index"
            }
        }
        assertEquals(listOf(0, 1, 2), List(3) { started.receive() }.sorted())
        assertEquals("interactive", pool.submit(background = false) { "interactive" }.await())
        assertFalse(backgrounds.any { it.isCompleted })
        assertEquals(0, started.receive())

        release.complete(Unit)
        assertEquals(List(3) { "background-$it" }, backgrounds.map { it.await() })
        pool.awaitFinished(4)
        assertEquals(listOf(0, 0, 0), pool.pending())
    }

    @Test
    fun nextInteractiveRequestUsesSlotThatCanStillYieldAtEqualLoad() = withPool(2) { pool ->
        val started = Channel<Int>(Channel.UNLIMITED)
        val release = CompletableDeferred<Unit>()
        val backgrounds = List(2) { index ->
            pool.submit(background = true) {
                started.send(index)
                release.await()
                "background-$index"
            }
        }
        assertEquals(listOf(0, 1), List(2) { started.receive() }.sorted())
        assertEquals("first", pool.submit(background = false) { "first" }.await())
        assertEquals(0, started.receive())

        assertEquals("second", pool.submit(background = false) { "second" }.await())
        assertEquals(1, started.receive())
        assertFalse(backgrounds.any { it.isCompleted })

        release.complete(Unit)
        assertEquals(listOf("background-0", "background-1"), backgrounds.map { it.await() })
        pool.awaitFinished(4)
        assertEquals(listOf(0, 0), pool.pending())
    }

    @Test
    fun resumedBackgroundKeepsItsTurnAndCancelledForegroundDoesNotPreempt() = withPool(1) { pool ->
        val started = Channel<Unit>(Channel.UNLIMITED)
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val background = pool.submit(background = true) {
            order += "start"
            started.send(Unit)
            release.await()
            order += "finished"
            "background"
        }
        started.receive()
        pool.submit(background = false) { error("cancelled before running") }.cancel()
        pool.awaitFinished(1)
        assertEquals(listOf("start"), order)

        assertEquals("first", pool.submit(background = false) { "first" }.await())
        started.receive()
        val second = pool.submit(background = false) {
            order += "second"
            "second"
        }
        assertNull(withTimeoutOrNull(50) { second.await() })
        release.complete(Unit)
        assertEquals("background", background.await())
        assertEquals("second", second.await())
        assertEquals(listOf("start", "start", "finished", "second"), order)
        pool.awaitFinished(3)
        assertEquals(listOf(0), pool.pending())
    }

    @Test
    fun queuedBackgroundGetsATurnWithinABurstOfForegroundWork() = withPool(1) { pool ->
        val order = mutableListOf<String>()
        repeat(8) { index ->
            pool.submit(background = false) {
                order += "high-$index"
                "high"
            }
        }
        pool.submit(background = true) {
            order += "low"
            "low"
        }
        pool.awaitFinished(9)
        assertEquals(listOf("high-0", "high-1", "high-2", "high-3", "low", "high-4", "high-5", "high-6", "high-7"), order)
        assertEquals(listOf(0), pool.pending())
    }

    @Test
    fun idleSlotDoesNotCarryForegroundBurstIntoTheNextRequest() = withPool(1) { pool ->
        repeat(4) { pool.submit(background = false) { "done" } }
        pool.awaitFinished(4)
        val started = CompletableDeferred<Unit>()
        val background = pool.submit(background = true) {
            started.complete(Unit)
            awaitCancellation()
        }
        started.await()
        assertEquals("interactive", pool.submit(background = false) { "interactive" }.await())
        background.cancel()
        pool.awaitFinished(2)
        assertEquals(listOf(0), pool.pending())
    }

    private fun withPool(size: Int, test: suspend (Fixture) -> Unit) = runBlocking {
        val pool = Fixture(this, size)
        try {
            withTimeout(5_000) { test(pool) }
        } finally {
            pool.close()
        }
    }

    private class Fixture(scope: CoroutineScope, size: Int) {
        private val balancer = SlotLoadBalancer(size)
        private val finished = Channel<Unit>(Channel.UNLIMITED)
        private val slots = List(size) {
            Channel<SdkSlotTask<String>>(Channel.UNLIMITED) to Channel<SdkSlotTask<String>>(Channel.UNLIMITED)
        }
        private val workers = slots.mapIndexed { index, (high, low) ->
            scope.launch {
                runSdkSlot(high, low, { balancer.setBackgroundBlockingForeground(index, it) }) { background ->
                    balancer.release(index, background)
                    finished.trySend(Unit).getOrThrow()
                }
            }
        }

        fun submit(background: Boolean, invoke: suspend () -> String) =
            SdkSlotTask(background, invoke).let { task ->
                val (high, low) = slots[balancer.reserve(background)]
                (if (background) low else high).trySend(task).getOrThrow()
                task.result
            }

        fun pending(): List<Int> = balancer.snapshot()

        suspend fun awaitFinished(count: Int) {
            repeat(count) { finished.receive() }
        }

        fun close() = workers.forEach { it.cancel() }
    }
}
