package dev.clawd.companion

import android.app.NotificationManager
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ControllerNoticeIsolationSmoke {
    private val peer = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Desktop", "b".repeat(64))
    private val received = mutableListOf<StatusNotices.Kind>()

    @After fun drain() = Snapshot.sendApplyNotifications()

    private fun report(activity: String, n: Int) = peer.device(LanStatus.Online).copy(
        allowed = true, sessions = listOf(LanSession("same", "Codex", "project", "title", n.toLong(), activity))
    )

    private fun CoroutineScope.controller(observe: Boolean = true, read: (Int) -> LanDevice): LanController {
        val reads = AtomicInteger()
        return LanController(RuntimeEnvironment.getApplication(), this, loadPeers = { listOf(peer) },
            receiptLedger = ReceiptLedger(TestReceipts()), syncPeer = { read(reads.incrementAndGet()) },
            onStatusNotices = if (observe) ({ kinds -> received.addAll(kinds) }) else null)
    }

    private suspend fun await(done: () -> Boolean) {
        withTimeout(5000) { while (!done()) delay(5) }
    }

    private suspend fun LanController.version(n: Int) {
        await { devices.singleOrNull()?.sessions?.singleOrNull()?.updatedAtMillis == n.toLong() }
    }

    @Test fun pairingResetRequiresFreshResultsFromEachPeer() {
        val observer = ForegroundNotices { received.addAll(it) }
        val first = report("idle", 1)
        val second = first.copy(id = "other")
        val initial = listOf(first, second)
        observer.accepted(first.id, initial)
        observer.accepted(second.id, initial)
        observer.reset()
        // The UI still has the old second row when the first peer reconnects.
        val a = report("attention", 2)
        val b = report("interrupted", 2).copy(id = second.id)
        observer.accepted(a.id, listOf(a, second))
        observer.accepted(b.id, listOf(a, b))
        assertTrue(received.isEmpty())
        observer.accepted(b.id, listOf(a, report("attention", 3).copy(id = b.id)))
        assertEquals(listOf(StatusNotices.Kind.Attention), received)
    }

    @Test fun cancelledPollCannotAdvanceTheBaselineOrPublishAfterPause() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lan = controller { n ->
            when (n) {
                1 -> report("idle", n)
                2 -> {
                    entered.countDown()
                    check(release.await(8, TimeUnit.SECONDS))
                    report("attention", n)
                }
                3 -> report("interrupted", n)
                else -> report("attention", n)
            }
        }
        try {
            lan.start()
            lan.version(1)
            lan.refresh()
            await { entered.count == 0L }
            lan.stop()
            assertTrue(visibleSessions(lan.devices).isEmpty())
            lan.start()
            release.countDown()
            lan.version(3)
            assertTrue(received.isEmpty())
            lan.refresh()
            lan.version(4)
            assertEquals(listOf(StatusNotices.Kind.Attention), received)
        } finally {
            release.countDown()
            lan.stop()
        }
    }

    @Test fun wrongSourceDisconnectAndRevocationBreakContinuity() = runBlocking {
        val lan = controller { n ->
            when (n) {
                1 -> report("idle", n)
                2 -> report("attention", n).copy(id = "other")
                3 -> report("attention", n)
                4 -> throw IOException()
                5 -> report("interrupted", n)
                6 -> report("attention", n)
                else -> throw LanFailure("revoked")
            }
        }
        try {
            lan.start()
            lan.version(1)
            lan.refresh()
            await { lan.devices.single().status == LanStatus.Untrusted }
            assertEquals(peer.pin, lan.devices.single().id)
            assertTrue(visibleSessions(lan.devices).isEmpty())
            lan.refresh()
            lan.version(3)
            lan.refresh()
            await { lan.devices.single().status == LanStatus.Offline }
            lan.networkAvailable()
            lan.version(5)
            assertTrue(received.isEmpty())
            lan.refresh()
            lan.version(6)
            assertEquals(listOf(StatusNotices.Kind.Attention), received)
            lan.refresh()
            await { lan.devices.single().status == LanStatus.Revoked }
            assertTrue(visibleSessions(lan.devices).isEmpty())
            assertEquals(1, received.size)
        } finally {
            lan.stop()
        }
    }

    @Test fun defaultControllerUpdatesRowsWithoutPostingNotifications() = runBlocking {
        val manager = RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java)
        val before = manager.activeNotifications.map { it.key }
        val lan = controller(observe = false) { report(if (it == 1) "idle" else "attention", it) }
        try {
            lan.start()
            lan.version(1)
            lan.refresh()
            lan.version(2)
            assertTrue(visibleSessions(lan.devices).single().needsAttention)
            assertEquals(before, manager.activeNotifications.map { it.key })
        } finally {
            lan.stop()
        }
    }
}
