package dev.clawd.companion

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class LanRecoveryTest {
    private val offline = LanDevice("test", "Desk", "localhost", LanStatus.Offline, transportLost = true)
    private val revoked = offline.copy(status = LanStatus.Revoked, transportLost = false)

    @Test fun retriesAreIndependentBoundedAndResetOnSuccess() {
        val a = LanRetry()
        val b = LanRetry()
        val delays = List(6) { a.next(true) / 1000 }
        val firstB = b.next(true)
        val resetA = a.next(false)
        println("A failures (seconds)=$delays; first B failure (ms)=$firstB; A success (ms)=$resetA")
        assertEquals(listOf(5L, 10L, 20L, 40L, 60L, 60L), delays)
        assertEquals(5000L, firstB)
        assertEquals(5000L, resetA)
        assertEquals(5000L, a.next(true))
        assertEquals(10000L, b.next(true))
    }

    @Test fun eachPeerConsumesARecoveryWhileBusyOrWaitingWithoutParallelRequests() = runBlocking {
        val recovery = LanRecovery()
        val gate = CompletableDeferred<Unit>()
        var a = 0
        var b = 0
        val slow = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.poll("A", {
                if (++a == 1) { gate.await(); offline } else revoked
            }) {}
        }
        val fast = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.poll("B", { if (++b == 1) offline else revoked }) {}
        }
        repeat(20) { recovery.available() }
        withTimeout(2000) { fast.join() }
        println("A blocked, B waiting, 20 recovery events: requests A=$a B=$b")
        assertEquals(2, b)
        assertEquals(1, a)
        gate.complete(Unit)
        withTimeout(2000) { slow.join() }
        println("A released: requests A=$a B=$b")
        assertEquals(2, a)
    }

    @Test fun aBurstDuringIoQueuesOnlyOneRetryAndNoReplayOnRestart() = runBlocking {
        val recovery = LanRecovery()
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val retried = CompletableDeferred<Unit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.poll("A", {
                if (++calls == 1) gate.await() else retried.complete(Unit)
                offline
            }) {}
        }
        repeat(50) { recovery.available() }
        gate.complete(Unit)
        withTimeout(2000) { retried.await() }
        repeat(3) { yield() }
        println("50 events during first request, then completion: requests=$calls")
        assertEquals(2, calls)
        job.cancelAndJoin()
        recovery.available()
        val fresh = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.poll("A", { calls++; offline }) {}
        }
        yield()
        println("Stop, recovery event, start: cumulative requests=$calls")
        assertEquals(3, calls)
        fresh.cancelAndJoin()
    }

    @Test fun stopDiscardsALateResponseEvenWhenSocketCannotCancel() = runBlocking {
        val recovery = LanRecovery()
        val socket = CompletableDeferred<Unit>()
        var published = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.poll("A", { withContext(NonCancellable) { socket.await() }; offline }) { published = true }
        }
        job.cancel()
        recovery.available()
        socket.complete(Unit)
        job.join()
        println("Stop, recovery, late response: published=$published")
        assertFalse(published)
    }

    @Test fun repeatedRefreshWaitsForOldSocketWithoutBlockingAnotherPeer() = runBlocking {
        val recovery = LanRecovery()
        val socket = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val old = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.poll("A", {
                events += "A1-start"
                withContext(NonCancellable) { socket.await() }
                events += "A1-end"
                offline
            }) { fail("cancelled response published") }
        }
        old.cancel()
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.poll("A", { events += "A2"; revoked }) {}
        }
        cancelled.cancelAndJoin()
        val replacement = launch(start = CoroutineStart.UNDISPATCHED) {
            recovery.poll("A", { events += "A3"; revoked }) {}
        }
        recovery.poll("B", { events += "B"; revoked }) {}
        socket.complete(Unit)
        withTimeout(2000) { old.join(); replacement.join() }
        println("A twice restarted while busy: $events")
        assertEquals(listOf("A1-start", "B", "A1-end", "A3"), events)
    }

    @Test fun revocationPublishesOnceAndIgnoresQueuedAndFutureRecovery() = runBlocking {
        val recovery = LanRecovery()
        var calls = 0
        val snapshots = mutableListOf<LanDevice>()
        recovery.poll("A", { calls++; recovery.available(); revoked }) { snapshots.add(it) }
        recovery.available()
        println("Recovery during request, revoked response, recovery: requests=$calls publications=${snapshots.size}")
        assertEquals(1, calls)
        assertEquals(listOf(revoked), snapshots)
    }
}
