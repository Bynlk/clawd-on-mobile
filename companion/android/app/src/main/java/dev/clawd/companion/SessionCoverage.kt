package dev.clawd.companion

internal data class SessionCoverage(val connecting: Int, val offline: Int)

internal fun sessionCoverage(devices: List<LanDevice>): SessionCoverage? {
    if (devices.size < 2) return null
    val occurrences = devices.groupingBy { it.id }.eachCount()
    var readable = false
    var connecting = 0
    var offline = 0
    for (device in devices) {
        if (device.summaryDenied || device.id.isBlank() || occurrences[device.id] != 1) continue
        when (device.status) {
            LanStatus.Online -> if (device.allowed) readable = true
            LanStatus.Connecting -> connecting++
            // Protocol failures can also map to Offline without a network outage.
            LanStatus.Offline -> if (device.transportLost) offline++
            LanStatus.Revoked, LanStatus.Untrusted -> Unit
        }
    }
    return if (readable && connecting + offline > 0) SessionCoverage(connecting, offline) else null
}
