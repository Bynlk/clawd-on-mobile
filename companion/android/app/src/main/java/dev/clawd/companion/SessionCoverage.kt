package dev.clawd.companion

internal data class SessionCoverage(val connecting: Int, val offline: Int, val delayed: Int = 0)

internal fun sessionCoverage(devices: List<LanDevice>, now: Long? = null): SessionCoverage? {
    val occurrences = devices.groupingBy { it.id }.eachCount()
    var readable = false
    var connecting = 0
    var offline = 0
    var delayed = 0
    for (device in devices) {
        if (device.summaryDenied || device.id.isBlank() || occurrences[device.id] != 1) continue
        when (device.status) {
            LanStatus.Online -> if (device.allowed) {
                readable = true
                val readAt = device.summaryReadAtMillis
                if (now != null && readAt != null && readAt > 0L && now >= readAt && now - readAt >= 60_000L) {
                    delayed++
                }
            }
            LanStatus.Connecting -> connecting++
            // Protocol failures can also map to Offline without a network outage.
            LanStatus.Offline -> if (device.transportLost) offline++
            LanStatus.Revoked, LanStatus.Untrusted -> Unit
        }
    }
    return if (readable && connecting + offline + delayed > 0) SessionCoverage(connecting, offline, delayed) else null
}
