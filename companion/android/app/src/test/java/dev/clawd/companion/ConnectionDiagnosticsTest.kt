package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ConnectionDiagnosticsTest {
    private val peer = LanDevice("private-pin", "private-name", "private-host", LanStatus.Online,
        allowed = true, code = "private-code", summaryReadAtMillis = 654321L,
        sessions = listOf(LanSession("private-id", "private-agent", "private-project", "private-title", 1L)))
    private fun report(vararg rows: LanDevice) = connectionDiagnostics(PairingLoad.Ready, rows.toList())

    @Test fun staleSnapshotsCannotTurnReadFailureOrLoadingIntoZeroOrReady() {
        assertEquals(ConnectionDiagnostics(emptyMap(), ConnectionState.Loading),
            connectionDiagnostics(PairingLoad.Loading, listOf(peer)))
        assertEquals(ConnectionDiagnostics(emptyMap(), ConnectionState.LoadFailed),
            connectionDiagnostics(PairingLoad.Failed, listOf(peer)))
        assertEquals(ConnectionDiagnostics(emptyMap(), ConnectionState.Empty), report())
    }

    @Test fun mixedSnapshotSelectsOnePriorityRegardlessOfOrderAndOmitsPrivateData() {
        val rows = listOf(peer, peer.copy(id = "b"), peer.copy(id = "c", allowed = false),
            peer.copy(id = "d", status = LanStatus.Offline, transportLost = true),
            peer.copy(id = "e", status = LanStatus.Untrusted))
        val result = connectionDiagnostics(PairingLoad.Ready, rows)
        assertEquals(result, connectionDiagnostics(PairingLoad.Ready, rows.reversed()))
        assertEquals(ConnectionState.Identity, result.priority)
        assertEquals(listOf(ConnectionState.Identity, ConnectionState.Denied,
            ConnectionState.Offline, ConnectionState.Ready), result.counts.keys.toList())
        assertEquals(listOf(1, 1, 1, 2), result.counts.values.toList())
        assertFalse(result.toString().contains("private"))
        assertFalse(result.toString().contains("654321"))
    }

    @Test fun unreadableSourcesAreDistinctAndRecoveryRecomputesPriority() {
        val rows = listOf(peer.copy(id = "r", status = LanStatus.Revoked),
            peer.copy(id = "d", allowed = false),
            peer.copy(id = "s", status = LanStatus.Offline),
            peer.copy(id = "o", status = LanStatus.Offline, transportLost = true),
            peer.copy(id = "c", status = LanStatus.Connecting))
        val order = listOf(ConnectionState.Revoked, ConnectionState.Denied, ConnectionState.SyncFailed,
            ConnectionState.Offline, ConnectionState.Connecting)
        rows.indices.forEach { i ->
            val result = connectionDiagnostics(PairingLoad.Ready, rows.drop(i))
            assertEquals(order.drop(i), result.counts.keys.toList())
            assertEquals(order[i], result.priority)
        }
        assertEquals(ConnectionDiagnostics(mapOf(ConnectionState.Ready to 1), ConnectionState.Ready), report(peer))
    }

    @Test fun blankOrConflictingIdentityCannotCountAsHealthy() {
        val result = report(peer, peer.copy(status = LanStatus.Revoked), peer.copy(id = " "))
        assertEquals(ConnectionDiagnostics(mapOf(ConnectionState.Identity to 2), ConnectionState.Identity), result)
    }

    @Test fun deniedSummarySurvivesConnectingAndTransportFailure() {
        val denied = peer.copy(allowed = false, summaryDenied = true)
        val result = report(denied.copy(status = LanStatus.Connecting),
            denied.copy(id = "b", status = LanStatus.Offline, transportLost = true))
        assertEquals(ConnectionDiagnostics(mapOf(ConnectionState.Denied to 2), ConnectionState.Denied), result)
    }

    @Test fun previousDenialDoesNotMaskAProtocolFailure() {
        val denied = peer.copy(allowed = false)
        val failure = peer.copy(status = LanStatus.Offline, allowed = false, sessions = emptyList())
        val badResponse = denied.acceptSummary(failure) { error("No read") }
        assertEquals(ConnectionState.SyncFailed, report(badResponse).priority)
        val lost = badResponse.acceptSummary(failure.copy(transportLost = true)) { error("No read") }
        assertEquals(ConnectionState.Denied, report(lost).priority)
    }
}
