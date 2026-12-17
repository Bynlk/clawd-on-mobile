package dev.clawd.companion

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
// Keep the controller-only runBlocking lifecycle in its own Robolectric sandbox.
// The Compose device-page and scanner cases run on 34 with their own main looper.
@Config(sdk = [35])
class PairingIsolationSmoke {
    // This controller-only test changes snapshot state without mounting a Compose
    // host. Flush pending writes before the shared Robolectric looper is reset.
    @After fun drainStateWrites() {
        Snapshot.sendApplyNotifications()
    }

    private suspend fun awaitState(done: () -> Boolean) {
        withTimeout(5000) { while (!done()) delay(5) }
    }

    @Test fun supersededReadDoesNotPublishAnOldDeviceOrInitiateSync() = runBlocking {
        val version = AtomicInteger()
        val reads = AtomicInteger()
        val old = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "old", "c".repeat(64))
        val latest = LanCredentials("192.168.1.3", 3333, "b".repeat(64), "new", "d".repeat(64))
        val lan = LanController(RuntimeEnvironment.getApplication(), this, loadPeers = {
            if (reads.incrementAndGet() == 1) {
                version.incrementAndGet()
                listOf(old)
            } else listOf(latest)
        }, pairingRevision = { version.get().toLong() }, receiptLedger = ReceiptLedger(TestReceipts()))
        awaitState { lan.pairingLoad == PairingLoad.Ready }
        assertEquals(2, reads.get())
        assertEquals(listOf(latest.pin), lan.devices.map { it.id })
        assertEquals(LanStatus.Connecting, lan.devices.single().status)
        assertTrue(visibleSessions(lan.devices).isEmpty())
    }

    @Test fun receiptReadFailureRemainsIndependentAfterPairingRecovery() = runBlocking {
        val reads = AtomicInteger()
        val store = TestReceipts().apply { fail = true }
        val lan = LanController(RuntimeEnvironment.getApplication(), this, loadPeers = {
            if (reads.incrementAndGet() == 1) throw IOException()
            emptyList()
        }, receiptLedger = ReceiptLedger(store))
        awaitState { lan.pairingLoad == PairingLoad.Failed }
        lan.start()
        awaitState { lan.error == "storage" }
        assertEquals(PairingLoad.Ready, lan.pairingLoad)
        lan.retryPairingLoad()
        assertEquals("storage", lan.error)
        store.fail = false
        lan.refresh()
        awaitState { lan.error == null }
        assertEquals(2, reads.get())
        lan.stop()
    }
}
