package dev.clawd.companion

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.security.MessageDigest

internal enum class SessionSort { Activity, Status }

private fun digestId(id: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
    val hex = "0123456789abcdef"
    return buildString(64) {
        for (byte in bytes) {
            append(hex[(byte.toInt() ushr 4) and 15])
            append(hex[byte.toInt() and 15])
        }
    }
}

// A separate device prefix allows revocation without keeping a history of session IDs.
internal fun markKey(row: SessionRow) = digestId(row.deviceId) + ":" + digestId(row.stableKey)

internal data class MarkSet(
    val favorites: Set<String> = emptySet(),
    val pins: Set<String> = emptySet(),
) {
    fun withoutDevice(id: String): MarkSet {
        val prefix = digestId(id) + ":"
        return MarkSet(favorites.filterNotTo(mutableSetOf()) { it.startsWith(prefix) },
            pins.filterNotTo(mutableSetOf()) { it.startsWith(prefix) })
    }

    fun ordered(rows: List<SessionRow>, favoritesOnly: Boolean, sort: SessionSort): List<SessionRow> {
        if (favoritesOnly && favorites.isEmpty()) return emptyList()
        val keys = if (favoritesOnly || pins.isNotEmpty()) rows.associate { it.stableKey to markKey(it) }
            else emptyMap()
        val visible = if (favoritesOnly) rows.filter { keys[it.stableKey] in favorites } else rows
        return visible.sortedWith(compareByDescending<SessionRow> { it.needsAttention }
            .thenByDescending { keys[it.stableKey] in pins }
            .thenBy { if (sort == SessionSort.Status) statusRank(it.activity) else 0 }
            .thenByDescending { it.updatedAtMillis })
    }
}

private fun statusRank(activity: String?) = when (activity) {
    "attention" -> 0
    "interrupted" -> 1
    "running" -> 2
    "done" -> 3
    "idle" -> 4
    else -> 5
}

internal fun shouldClearMarks(device: LanDevice) = device.status == LanStatus.Revoked ||
    (device.status == LanStatus.Online && !device.allowed)

internal class SessionMarks(
    context: Context,
    private val canChange: (SessionRow) -> Boolean = { true },
) {
    private val store = context.getSharedPreferences("session_marks", Context.MODE_PRIVATE)
    private fun read(name: String) = (store.all[name] as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty()
    private var marks by mutableStateOf(MarkSet(read("favorites"), read("pins")))
    var sort by mutableStateOf(SessionSort.entries.find { it.name == store.all["sort"] } ?: SessionSort.Activity)
        private set

    fun chooseSort(value: SessionSort) {
        sort = value
        store.edit().putString("sort", value.name).apply()
    }

    fun favorite(row: SessionRow) = marks.favorites.isNotEmpty() && markKey(row) in marks.favorites
    fun pinned(row: SessionRow) = marks.pins.isNotEmpty() && markKey(row) in marks.pins
    fun ordered(rows: List<SessionRow>, favoritesOnly: Boolean) = marks.ordered(rows, favoritesOnly, sort)

    fun toggleFavorite(row: SessionRow) {
        if (canChange(row)) save(marks.copy(favorites = marks.favorites.toggle(markKey(row))))
    }

    fun togglePinned(row: SessionRow) {
        if (canChange(row)) save(marks.copy(pins = marks.pins.toggle(markKey(row))))
    }

    fun clearDevice(id: String) {
        if (marks.favorites.isNotEmpty() || marks.pins.isNotEmpty()) save(marks.withoutDevice(id))
    }

    private fun Set<String>.toggle(key: String) = if (key in this) this - key else this + key

    private fun save(next: MarkSet) {
        if (marks == next) return
        marks = next
        store.edit().putStringSet("favorites", next.favorites).putStringSet("pins", next.pins).apply()
    }
}
