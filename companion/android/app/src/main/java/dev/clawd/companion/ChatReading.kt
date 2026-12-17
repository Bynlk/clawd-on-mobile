package dev.clawd.companion

/** Lives only within a single authorized dialog. Keep at most one deferred latest page. */
internal class ChatReading(
    val history: LanHistory? = null,
    val pending: LanHistory? = null
) {
    fun receive(page: LanHistory, older: Boolean, follow: Boolean): ChatReading {
        val current = history ?: return if (older) this else ChatReading(page)
        if (older) return ChatReading(current.merge(page, older = true), pending)
        if (current.messages.isEmpty()) return ChatReading(page)
        if (follow) return ChatReading(current.merge(page, older = false))

        // Polls deserialize fresh objects. A different cursor alone is not new content.
        if (page.messages.isNotEmpty() && current.hasSameTail(page)) {
            return if (pending == null) this else ChatReading(current)
        }
        return ChatReading(current, page)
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
