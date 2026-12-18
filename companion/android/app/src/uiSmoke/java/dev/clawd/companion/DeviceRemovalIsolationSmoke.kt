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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeviceRemovalIsolationSmoke {
    @After fun drain() = Snapshot.sendApplyNotifications()

    @Test fun failedLocalSavePreservesBothDevicesAndNeverCallsTheComputer() = scenario(true, null, "storage")
    @Test fun offlineRemovalIsLocalAndClearsOnlySelectedReceipts() = scenario(false, "offline", "forgetOffline")
    @Test fun alreadyRevokedIsAnIdempotentRemoval() = scenario(false, "revoked", null)
    @Test fun relayRemovalClearsOnlySelectedPairingWithoutSendingForget() = scenario(false, null, null, true)
    @Test fun failedRelayRemovalPreservesRememberedRoute() = scenario(true, null, "storage", true)

    private fun scenario(saveFails: Boolean, remoteError: String?, expectedError: String?, relayed: Boolean = false) = runBlocking {
        val a = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Studio", "c".repeat(64))
        val endpoint = RelayEndpoint("relay.example", 443, "e".repeat(64), "f".repeat(32), "1".repeat(64))
        val b = LanCredentials(a.host, a.port, "b".repeat(64), a.name, "d".repeat(64), if (relayed) endpoint else null)
        val targets = listOf(a, b)
        val pending = targets.associate { (it.pin to "same") to it.pin.take(32) }
        val receipts = TestReceipts().apply { saved = pending }
        val calls = mutableListOf<Pair<String, String>>()
        val lan = LanController(RuntimeEnvironment.getApplication(), this, loadPeers = { targets },
            receiptLedger = ReceiptLedger(receipts),
            syncPeer = {
                assertFalse(relayed && it.pin == b.pin)
                it.device(LanStatus.Online).copy(allowed = true)
            },
            syncRelay = { peer, _ -> peer.device(LanStatus.Online).copy(allowed = true) },
            removal = object : DeviceRemoval {
                override fun saveWithout(id: String) {
                    calls.add("save" to id)
                    if (saveFails) throw IOException()
                }
                override fun forget(id: String) {
                    calls.add("forget" to id)
                    if (remoteError != null) throw LanFailure(remoteError)
                }
            })
        try {
            lan.start()
            withTimeout(5000) { while (lan.devices.count { it.status == LanStatus.Online } != 2) delay(5) }
            lan.forget("unknown")
            assertFalse(lan.busy)
            lan.forget(b.pin)
            lan.forget(a.pin)
            withTimeout(5000) { while (lan.busy) delay(5) }
            assertEquals(expectedError, lan.error)
            val expected = if (saveFails) targets else listOf(a)
            assertEquals(expected.map { it.pin }, lan.devices.map { it.id })
            assertEquals(pending.filterKeys { key -> expected.any { it.pin == key.first } }, receipts.saved)
            assertEquals(relayed && saveFails, lan.usesRelay(b.pin))
            val steps = if (saveFails || relayed) listOf("save") else listOf("save", "forget")
            assertEquals(steps.map { it to b.pin }, calls)
        } finally {
            lan.stop()
        }
    }
}
