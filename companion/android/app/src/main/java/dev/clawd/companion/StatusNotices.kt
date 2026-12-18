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
    private val pending = mutableMapOf<Ticket, Pair<String, String>>()

    fun reset() {
        pending.clear()
        baseline = emptyMap()
    }

    fun take(ticket: Ticket): Kind? = pending.remove(ticket)?.let { baseline[it] }

    // Only the controller's in-memory presentation model retains source keys.
    fun reconcile(sources: MutableMap<Pair<String, String>, Kind>): Boolean {
        sources.entries.retainAll { (key, kind) -> baseline[key] == kind }
        val continued = sources.isNotEmpty()
        // A later poll cannot inherit an older presentation's buttons or deadline.
        if (!continued) {
            for (key in pending.values) sources[key] = checkNotNull(baseline[key])
        }
        pending.clear()
        return continued
    }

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
                pending[Ticket()] = key
            }
        }
        baseline = next
        return pending.keys.toList()
    }
}

internal class ForegroundNotice

/** One anonymous presentation per uninterrupted batch, with no queue. */
internal class NoticeWindow(private val clock: () -> Long) {
    private val model = StatusNotices()
    private val fresh = mutableSetOf<String>()
    private val sources = mutableMapOf<Pair<String, String>, StatusNotices.Kind>()
    private var started = 0L
    var current: ForegroundNotice? = null
        private set

    fun reset() {
        fresh.clear()
        model.reset()
        clear()
    }

    private fun clear() {
        sources.clear()
        current = null
    }

    fun accepted(pin: String, devices: List<LanDevice>) {
        val now = clock()
        if (now - started !in 0L until 8_000L) clear()
        fresh.add(pin)
        model.update(devices.filter { it.id in fresh })
        val continued = model.reconcile(sources)
        if (sources.isEmpty()) clear()
        else if (!continued) {
            started = now
            current = ForegroundNotice()
        }
    }

    fun remaining(notice: ForegroundNotice): Long {
        if (current !== notice) return 0L
        val elapsed = clock() - started
        if (sources.isNotEmpty() && elapsed in 0L until 8_000L) return 8_000L - elapsed
        clear()
        return 0L
    }

    fun take(notice: ForegroundNotice): Boolean {
        if (remaining(notice) == 0L) return false
        clear()
        return true
    }
}
