package dev.clawd.companion

internal const val CHAT_HISTORY_LIMIT = 500

/** Lives only within a single authorized dialog. Keep at most one deferred latest page. */
internal class ChatReading(
    val history: LanHistory? = null,
    val pending: LanHistory? = null,
    val limited: Boolean = false,
    private val superseded: Set<String> = emptySet()
) {
    fun replaced(message: LanMessage) = message.id in superseded

    // Keep only IDs of obsolete versions still displayed, never another page of text.
    // A subsequent poll may no longer include the edited message.
    private fun next(visible: LanHistory, deferred: LanHistory?, clipped: Boolean): ChatReading {
        if (deferred == null && superseded.isEmpty()) return ChatReading(visible, null, clipped)
        val previous = history?.messages.orEmpty().associateBy { it.id }
        val updates = deferred?.messages.orEmpty().associateBy { it.id }
        val stale = mutableSetOf<String>()
        for (message in visible.messages) {
            val old = previous[message.id]
            val newer = updates[message.id]
            if ((message.id in superseded && old != null && message.sameContent(old)) ||
                (newer != null && !message.sameContent(newer))) stale.add(message.id)
        }
        return ChatReading(visible, deferred, clipped, stale)
    }

    private fun bounded(merged: LanHistory, deferred: LanHistory? = null, clipped: Boolean = false): ChatReading {
        val count = merged.messages.size
        if (count > CHAT_HISTORY_LIMIT || (count == CHAT_HISTORY_LIMIT && merged.before != null)) {
            // The opaque cursor belongs to the original first item. It cannot survive a trim.
            return next(LanHistory(merged.messages.takeLast(CHAT_HISTORY_LIMIT), null, merged.activity), deferred, true)
        }
        return next(merged, deferred, clipped)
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
        if (page.messages.isNotEmpty() && current.hasSameTail(page) && page.activity.all { it in current.activity }) {
            return if (pending == null) this else next(current, null, limited)
        }
        return next(current, page, limited)
    }

    fun latest(): ChatReading = pending?.let { receive(it, older = false, follow = true) } ?: this

    private fun LanMessage.sameContent(other: LanMessage) =
        id == other.id && role == other.role && text == other.text &&
            at == other.at && truncated == other.truncated

    private fun LanHistory.hasSameTail(page: LanHistory): Boolean {
        val offset = messages.size - page.messages.size
        return offset >= 0 && page.messages.indices.all { index ->
            messages[offset + index].sameContent(page.messages[index])
        }
    }
}
