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

internal enum class ActivityFilter {
    All, Running, Done, Idle, Attention, Interrupted, Unavailable;

    fun matches(activity: String?): Boolean = this == All || this == when (activity) {
        "running" -> Running
        "done" -> Done
        "idle" -> Idle
        "attention" -> Attention
        "interrupted" -> Interrupted
        else -> Unavailable
    }
}

internal fun matchingSessions(
    rows: List<SessionRow>,
    query: String,
    attentionOnly: Boolean = false,
    activityFilter: ActivityFilter = ActivityFilter.All,
): List<SessionRow> {
    val term = query.trim()
    return rows.filter { row ->
        activityFilter.matches(row.activity) && (!attentionOnly || row.needsAttention) &&
            (term.isEmpty() || listOf(row.device, row.agent, row.project, row.title)
                .any { it.contains(term, ignoreCase = true) })
    }.sortedWith(compareByDescending<SessionRow> { it.needsAttention }.thenByDescending { it.updatedAtMillis })
}

internal data class BrowserGroup(
    val path: List<String>,
    val label: String,
    val rows: List<SessionRow>,
    val children: List<BrowserGroup>,
)

private enum class GroupField(val key: (SessionRow) -> String, val label: (SessionRow) -> String = key) {
    Device(SessionRow::deviceId, SessionRow::device),
    Agent(SessionRow::agent),
    Project(SessionRow::project),
}

internal enum class GroupOrder(vararg private val fields: GroupField) {
    DeviceAgentProject(GroupField.Device, GroupField.Agent, GroupField.Project),
    DeviceProjectAgent(GroupField.Device, GroupField.Project, GroupField.Agent),
    AgentDeviceProject(GroupField.Agent, GroupField.Device, GroupField.Project),
    AgentProjectDevice(GroupField.Agent, GroupField.Project, GroupField.Device),
    ProjectDeviceAgent(GroupField.Project, GroupField.Device, GroupField.Agent),
    ProjectAgentDevice(GroupField.Project, GroupField.Agent, GroupField.Device);

    fun groups(rows: List<SessionRow>, path: List<String>): List<BrowserGroup> {
        val field = fields.getOrNull(path.size) ?: return emptyList()
        return rows.groupBy(field.key).map { (key, members) ->
            val next = path + key
            BrowserGroup(next, field.label(members.first()), members, groups(members, next))
        }
    }
}

internal fun sessionGroups(
    rows: List<SessionRow>,
    path: List<String> = emptyList(),
    order: GroupOrder = GroupOrder.DeviceAgentProject,
): List<BrowserGroup> = order.groups(rows, path)
