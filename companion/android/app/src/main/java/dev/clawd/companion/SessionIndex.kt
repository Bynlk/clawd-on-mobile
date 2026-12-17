package dev.clawd.companion

internal data class SessionRow(
    val id: String,
    val deviceId: String,
    val device: String,
    val agent: String,
    val project: String,
    val title: String,
    val updatedAtMillis: Long,
    val activity: String? = null,
    // Keep reply text out of search, groups, click callbacks and row diagnostics.
    val hasSharedReply: Boolean = false,
    val chat: String? = null,
    val chatEpoch: String? = null,
) {
    val needsAttention get() = activity == "interrupted" || activity == "attention"
    val stableKey get() = "${deviceId.length}:$deviceId$id"
}

internal fun emptySessionHint(devices: List<LanDevice>): Int = when {
    devices.isEmpty() -> R.string.browser_unpaired
    devices.any { it.status == LanStatus.Online && it.allowed } -> R.string.browser_no_active
    devices.any { it.status == LanStatus.Online } -> R.string.browser_no_permission
    devices.any { it.status == LanStatus.Connecting } -> R.string.link_connecting
    else -> R.string.browser_offline
}

internal fun matchingSessions(rows: List<SessionRow>, query: String, attentionOnly: Boolean = false): List<SessionRow> {
    val term = query.trim()
    return rows.filter { row ->
        (!attentionOnly || row.needsAttention) && (term.isEmpty() || listOf(row.device, row.agent, row.project, row.title)
            .any { it.contains(term, ignoreCase = true) })
    }.sortedWith(compareByDescending<SessionRow> { it.needsAttention }.thenByDescending { it.updatedAtMillis })
}

internal data class BrowserGroup(
    val path: List<String>,
    val label: String,
    val rows: List<SessionRow>,
    val children: List<BrowserGroup>,
)

internal fun sessionGroups(rows: List<SessionRow>, path: List<String> = emptyList()): List<BrowserGroup> {
    if (path.size >= 3) return emptyList()
    return rows.groupBy {
        when (path.size) {
            0 -> it.deviceId
            1 -> it.agent
            else -> it.project
        }
    }.map { (key, members) ->
        val next = path + key
        BrowserGroup(next, if (path.isEmpty()) members.first().device else key,
            members, sessionGroups(members, next))
    }
}
