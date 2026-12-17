package dev.clawd.companion

internal data class SessionRow(
    val id: String,
    val deviceId: String,
    val device: String,
    val agent: String,
    val project: String,
    val title: String,
    val updatedAtMillis: Long,
)

internal fun matchingSessions(rows: List<SessionRow>, query: String): List<SessionRow> {
    val term = query.trim()
    return rows.filter { row ->
        term.isEmpty() || listOf(row.device, row.agent, row.project, row.title)
            .any { it.contains(term, ignoreCase = true) }
    }.sortedByDescending { it.updatedAtMillis }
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
