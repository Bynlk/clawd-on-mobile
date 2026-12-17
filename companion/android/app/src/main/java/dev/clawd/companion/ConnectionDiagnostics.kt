package dev.clawd.companion

// Declaration order is the order of the single suggested next action.
internal enum class ConnectionState {
    Loading, LoadFailed, Empty, Identity, Revoked, Denied, SyncFailed, Offline, Connecting, Ready
}

internal data class ConnectionDiagnostics(
    val counts: Map<ConnectionState, Int>,
    val priority: ConnectionState,
)

internal fun connectionDiagnostics(load: PairingLoad, devices: List<LanDevice>): ConnectionDiagnostics {
    when (load) {
        PairingLoad.Loading -> return ConnectionDiagnostics(emptyMap(), ConnectionState.Loading)
        PairingLoad.Failed -> return ConnectionDiagnostics(emptyMap(), ConnectionState.LoadFailed)
        PairingLoad.Ready -> if (devices.isEmpty()) return ConnectionDiagnostics(emptyMap(), ConnectionState.Empty)
    }

    // Count an ambiguous pairing once without guessing which record is current.
    val counts = sortedMapOf<ConnectionState, Int>()
    for ((id, records) in devices.groupBy { it.id }) {
        val state = if (id.isBlank() || records.size != 1) ConnectionState.Identity
            else records.single().diagnosticState()
        counts[state] = (counts[state] ?: 0) + 1
    }
    return ConnectionDiagnostics(counts, counts.firstKey())
}

private fun LanDevice.diagnosticState(): ConnectionState = when (status) {
    LanStatus.Untrusted -> ConnectionState.Identity
    LanStatus.Revoked -> ConnectionState.Revoked
    LanStatus.Online -> if (allowed) ConnectionState.Ready else ConnectionState.Denied
    LanStatus.Connecting -> if (summaryDenied) ConnectionState.Denied else ConnectionState.Connecting
    LanStatus.Offline -> when {
        !transportLost -> ConnectionState.SyncFailed
        summaryDenied -> ConnectionState.Denied
        else -> ConnectionState.Offline
    }
}
