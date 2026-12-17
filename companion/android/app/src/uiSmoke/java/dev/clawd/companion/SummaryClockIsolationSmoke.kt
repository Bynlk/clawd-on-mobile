package dev.clawd.companion

import androidx.compose.runtime.snapshots.Snapshot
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
class SummaryClockIsolationSmoke {
    @After fun drain() = Snapshot.sendApplyNotifications()

    private suspend fun await(done: () -> Boolean) {
        withTimeout(5000) { while (!done()) delay(5) }
    }

    @Test fun cancelledReadsCannotStampAndBackgroundClearsOfflineTime() = runBlocking {
        val peer = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Studio", "b".repeat(64))
        val attempts = AtomicInteger()
        var stamps = 0L
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val ok = peer.device(LanStatus.Online).copy(allowed = true, summaryReadAtMillis = 999L)
        val lan = LanController(RuntimeEnvironment.getApplication(), this, loadPeers = { listOf(peer) },
            receiptLedger = ReceiptLedger(TestReceipts()), summaryClock = { ++stamps },
            syncPeer = {
                when (attempts.incrementAndGet()) {
                    1, 6 -> ok
                    2 -> {
                        blocked.countDown()
                        check(release.await(8, TimeUnit.SECONDS))
                        ok
                    }
                    3, 4 -> throw IOException()
                    5 -> ok.copy(id = "other")
                    else -> ok.copy(host = "192.168.1.3")
                }
            })
        try {
            lan.start()
            await { lan.devices.singleOrNull()?.summaryReadAtMillis == 1L }
            lan.refresh()
            await { blocked.count == 0L }
            lan.refresh()
            release.countDown()
            await { lan.devices.single().status == LanStatus.Offline }
            assertEquals(1L, stamps)
            assertEquals(1L, lan.devices.single().summaryReadAtMillis)
            lan.stop()
            assertNull(lan.devices.single().summaryReadAtMillis)
            lan.start()
            await { attempts.get() >= 4 }
            lan.refresh()
            await { lan.devices.single().status == LanStatus.Untrusted }
            assertNull(lan.devices.single().summaryReadAtMillis)
            lan.refresh()
            await { lan.devices.single().summaryReadAtMillis == 2L }
            lan.refresh()
            await { lan.devices.single().status == LanStatus.Untrusted }
            assertNull(lan.devices.single().summaryReadAtMillis)
            assertEquals(2L, stamps)
        } finally {
            release.countDown()
            lan.stop()
        }
    }
}
