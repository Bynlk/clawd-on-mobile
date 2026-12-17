package dev.clawd.companion

import androidx.compose.runtime.*
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

internal val messageId = Regex("[a-f0-9]{32}")
internal val cursor = Regex("[a-f0-9]{48}")
private val forbidden = Regex("""(?![\n\t])[\p{Cc}\p{Cf}]""")

internal class LanMessage(val id: String, val role: String, val text: String, val at: Long, val truncated: Boolean)
internal class LanHistory(val messages: List<LanMessage>, val before: String?)

private fun validText(value: String, max: Int) = value.length <= max && value.isNotBlank() &&
    !forbidden.containsMatchIn(value) && value.toByteArray().decodeToString() == value

internal fun canSendText(value: String) = validText(value, 4000)

internal fun parseHistory(obj: JsonObject): LanHistory {
    fun JsonObject.field(name: String) = getAsJsonPrimitive(name).also { require(it.isString) }.asString
    val before = if (obj.get("before").isJsonNull) null else obj.field("before").also { require(cursor.matches(it)) }
    val list = obj.getAsJsonArray("messages")
    require(list.size() <= 50 && (list.size() != 0 || before == null))
    val messages = list.map { item ->
        val row = item.asJsonObject
        val id = row.field("id")
        val role = row.field("role")
        val text = row.field("text")
        val at = row.getAsJsonPrimitive("at")
        val truncated = row.getAsJsonPrimitive("truncated")
        require(messageId.matches(id) && (role == "user" || role == "assistant"))
        require(validText(text, 4096) && at.isNumber && truncated.isBoolean)
        LanMessage(id, role, text, at.asString.toLong().also { require(it in 0..9007199254740991L) }, truncated.asBoolean)
    }
    require(messages.distinctBy { it.id }.size == messages.size)
    return LanHistory(messages, before)
}

// Retain only contiguous pages. A burst larger than a full page needs a fresh paging cursor.
internal fun LanHistory.merge(page: LanHistory, older: Boolean): LanHistory {
    if (older) return LanHistory((page.messages + messages).distinctBy { it.id }, page.before)
    val start = messages.indexOfFirst { it.id == page.messages.firstOrNull()?.id }
    if (start < 0 || page.before == null) return page
    return LanHistory((messages.take(start) + page.messages).distinctBy { it.id }, before)
}

internal class ChatDrafts {
    private val values = mutableStateMapOf<String, String>()
    operator fun get(row: SessionRow) = values[row.stableKey].orEmpty()
    operator fun set(row: SessionRow, text: String) {
        if (text.isEmpty()) values.remove(row.stableKey)
        else if (row.chat == "write" && text.length <= 4000) values[row.stableKey] = text
    }
    fun retain(rows: List<SessionRow>) {
        val live = rows.filter { it.chat == "write" }.map { it.stableKey }.toSet()
        values.keys.toList().filterNot { it in live }.forEach { values.remove(it) }
    }
}

internal interface ChatTransport {
    fun history(peer: LanCredentials, sessionId: String, before: String? = null): LanHistory
    fun send(peer: LanCredentials, sessionId: String, operationId: String, text: String): String
    fun result(peer: LanCredentials, sessionId: String, operationId: String): String
}

internal class LanChat(
    private val client: ChatTransport,
    private val authorize: (SessionRow, Boolean) -> LanCredentials?
) {
    val drafts = ChatDrafts()
    // Only opaque lookup IDs survive a disconnect. Never retain a retry payload.
    private val pending = mutableMapOf<Pair<String, String>, String>()
    fun forget(deviceId: String) { pending.keys.removeAll { it.first == deviceId } }

    private suspend fun <T> call(row: SessionRow, write: Boolean, block: (LanCredentials) -> T): T {
        val peer = authorize(row, write) ?: throw LanFailure("denied")
        val response = withContext(Dispatchers.IO) { block(peer) }
        if (authorize(row, write) !== peer) throw LanFailure("denied")
        return response
    }

    suspend fun history(row: SessionRow, before: String?) =
        call(row, false) { client.history(it, row.id, before) }

    fun pending(row: SessionRow) = pending[row.deviceId to row.id]

    fun acknowledge(row: SessionRow) {
        pending.remove(row.deviceId to row.id)
    }

    suspend fun submit(row: SessionRow): String {
        val text = drafts[row]
        require(canSendText(text) && pending(row) == null && authorize(row, true) != null)
        val op = UUID.randomUUID().toString().replace("-", "")
        pending[row.deviceId to row.id] = op
        drafts[row] = ""
        val status = try {
            call(row, true) { client.send(it, row.id, op, text) }
        } catch (failure: IOException) {
            // Authorization can change after the desktop writes to the queue. A lost
            // connection or rejected response cannot prove that delivery failed.
            if ((failure as? LanFailure)?.reason != "busy") return "unknown"
            finish(row, op, "failed")
            if (authorize(row, true) != null) drafts[row] = text
            throw failure
        }
        if (status == "failed" && authorize(row, true) != null) drafts[row] = text
        return finish(row, op, status)
    }

    suspend fun check(row: SessionRow): String {
        val op = pending(row) ?: return "unknown"
        return finish(row, op, call(row, false) { client.result(it, row.id, op) })
    }

    private fun finish(row: SessionRow, op: String, status: String): String {
        if (pending(row) == op && status != "unknown") pending.remove(row.deviceId to row.id)
        return status
    }
}
