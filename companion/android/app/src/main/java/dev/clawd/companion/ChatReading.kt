package dev.clawd.companion

internal const val CHAT_HISTORY_LIMIT = 500

/** Lives only within a single authorized dialog. Keep at most one deferred latest page. */
internal class ChatReading(
    val history: LanHistory? = null,
    val pending: LanHistory? = null,
    val limited: Boolean = false
) {
    private fun bounded(merged: LanHistory, deferred: LanHistory? = null, clipped: Boolean = false): ChatReading {
        val count = merged.messages.size
        if (count > CHAT_HISTORY_LIMIT || (count == CHAT_HISTORY_LIMIT && merged.before != null)) {
            // The opaque cursor belongs to the original first item. It cannot survive a trim.
            return ChatReading(LanHistory(merged.messages.takeLast(CHAT_HISTORY_LIMIT), null), deferred, true)
        }
        return ChatReading(merged, deferred, clipped)
    }

    fun receive(page: LanHistory, older: Boolean, follow: Boolean): ChatReading {
        val current = history ?: return if (older) this else bounded(page)
        if (older) return if (limited) this else bounded(current.merge(page, older = true), pending)
        if (current.messages.isEmpty()) return bounded(page)
        if (follow) {
            val continuous = page.before != null && current.messages.any { it.id == page.messages.firstOrNull()?.id }
            return bounded(current.merge(page, older = false), clipped = limited && continuous)
        }

        // Polls deserialize fresh objects. A different cursor alone is not new content.
        if (page.messages.isNotEmpty() && current.hasSameTail(page)) {
            return if (pending == null) this else ChatReading(current, limited = limited)
        }
        return ChatReading(current, page, limited)
    }

    fun latest(): ChatReading = pending?.let { receive(it, older = false, follow = true) } ?: this

    private fun LanHistory.hasSameTail(page: LanHistory): Boolean {
        val offset = messages.size - page.messages.size
        return offset >= 0 && page.messages.indices.all { index ->
            val a = messages[offset + index]
            val b = page.messages[index]
            a.id == b.id && a.role == b.role && a.text == b.text &&
                a.at == b.at && a.truncated == b.truncated
        }
    }
}
