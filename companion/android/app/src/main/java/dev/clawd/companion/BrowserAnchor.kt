package dev.clawd.companion

/** Tab-host memory only. Keys can include private project names and device IDs. */
internal data class BrowserAnchor(val key: String, val offset: Int)
internal data class BrowserPosition(val index: Int, val offset: Int)

internal object BrowserKeys {
    fun recent(row: SessionRow): String = "recent:" + row.stableKey

    fun group(order: GroupOrder, path: List<String>): String =
        "group:" + order.name + ":" + encode(path)

    fun leaf(order: GroupOrder, path: List<String>, row: SessionRow): String =
        "leaf:" + order.name + ":" + encode(path + row.stableKey)

    // Length prefixes keep separators and empty segments inside their original fields.
    private fun encode(parts: List<String>) = buildString {
        for (part in parts) append(part.length).append(':').append(part)
    }
}

/** Use the current visible items, including fixed headers. Never reuse a stale list index. */
internal fun resolveBrowserAnchor(anchor: BrowserAnchor?, keys: List<String>): BrowserPosition {
    val start = BrowserPosition(0, 0)
    if (anchor == null) return start
    val index = keys.indexOf(anchor.key)
    if (index < 0 || index != keys.lastIndexOf(anchor.key)) return start
    return BrowserPosition(index, anchor.offset.coerceAtLeast(0))
}

internal fun validBrowserPath(path: List<String>, paths: Set<List<String>>): List<String> {
    for (size in path.size downTo 1) {
        val parent = path.take(size)
        if (parent in paths) return parent
    }
    return emptyList()
}
