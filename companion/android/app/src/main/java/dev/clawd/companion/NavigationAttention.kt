package dev.clawd.companion

/** Current global total, independent of filters, browsing position and notification history. */
internal fun navigationAttentionCount(devices: List<LanDevice>): Int {
    // Discard ambiguous devices before visibility filtering, including revoked duplicates.
    val unique = devices.groupBy { it.id }.mapNotNull { (id, copies) ->
        copies.singleOrNull()?.takeIf { id.isNotBlank() }
    }
    // Group before testing activity: an idle duplicate also makes the target ambiguous.
    return visibleSessions(unique, now = 0L)
        .groupBy { it.deviceId to it.id }
        .count { (key, rows) -> key.second.isNotBlank() && rows.singleOrNull()?.needsAttention == true }
}
