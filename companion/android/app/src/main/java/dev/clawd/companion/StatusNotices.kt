package dev.clawd.companion

/**
 * In-memory transition model only. Feed complete, accepted snapshots in order on
 * the controller thread, reset on pause and take synchronously before any handoff.
 * The next snapshot invalidates even unclaimed tickets. No delivery is scheduled.
 */
internal class StatusNotices {
    enum class Kind { Attention, Interrupted }

    // Object identity is the capability. Never attach row data or a back reference.
    class Ticket

    private var baseline: Map<Pair<String, String>, Kind?> = emptyMap()
    private val pending = mutableMapOf<Ticket, Kind>()

    fun reset() {
        pending.clear()
        baseline = emptyMap()
    }

    fun take(ticket: Ticket): Kind? = pending.remove(ticket)

    fun update(devices: List<LanDevice>): List<Ticket> {
        pending.clear()
        // Check collisions before filtering: a revoked duplicate must not be masked.
        val counts = devices.groupingBy { it.id }.eachCount()
        val unique = devices.filter { it.id.isNotBlank() && counts[it.id] == 1 }
        // Reply lifetime and chat access are irrelevant to activity transitions.
        val rows = visibleSessions(unique, now = 0L)
        val groups = rows.groupBy { it.deviceId to it.id }
        val next = mutableMapOf<Pair<String, String>, Kind?>()
        for ((key, group) in groups) {
            val row = group.singleOrNull() ?: continue
            if (row.id.isBlank()) continue
            val kind = when (row.activity) {
                "attention" -> Kind.Attention
                "interrupted" -> Kind.Interrupted
                "idle", "running", "done" -> null
                else -> continue
            }
            next[key] = kind
            if (kind != null && row.needsAttention && key in baseline && baseline[key] != kind) {
                pending[Ticket()] = kind
            }
        }
        baseline = next
        return pending.keys.toList()
    }
}
