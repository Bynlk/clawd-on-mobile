package dev.clawd.companion

import androidx.compose.runtime.*
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

internal val messageId = Regex("[a-f0-9]{32}")
internal val cursor = Regex("[a-f0-9]{48}")
private val forbidden = Regex("""(?![\n\t])[\p{Cc}\p{Cf}]""")

internal class LanMessage(val id: String, val role: String, val text: String, val at: Long, val truncated: Boolean)
internal enum class ChatToolKind { Command, Read, Edit, Search, Other }
internal data class ChatToolEvent(val id: String, val kind: ChatToolKind, val at: Long)
internal const val CHAT_ACTIVITY_LIMIT = 12
internal class LanHistory(val messages: List<LanMessage>, val before: String?, val activity: List<ChatToolEvent> = emptyList())

private fun validText(value: String, max: Int) = value.length <= max && value.isNotBlank() &&
    !forbidden.containsMatchIn(value) && value.toByteArray().decodeToString() == value

internal fun canSendText(value: String) = validText(value, 4000)

internal enum class DraftInsertResult { Inserted, TooLong, Unavailable }

private fun quotedDraft(draft: String, label: String, body: String): String {
    var run = 0
    var width = 3
    for (ch in body) {
        run = if (ch == '`') run + 1 else 0
        width = maxOf(width, run + 1)
    }
    val fence = "`".repeat(width)
    return buildString {
        if (draft.isNotEmpty()) append(draft).append("\n\n")
        append(label).append('\n').append(fence).append('\n')
        append(body).append('\n').append(fence)
    }
}

internal fun parseHistory(obj: JsonObject, includeActivity: Boolean = false): LanHistory {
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
    val activity = if (includeActivity) {
        val list = obj.getAsJsonArray("activity")
        require(list.size() <= CHAT_ACTIVITY_LIMIT)
        list.map { item ->
            val row = item.asJsonObject
            require(row.keySet() == setOf("id", "kind", "at"))
            val id = row.field("id").also { require(messageId.matches(it)) }
            val kind = when (row.field("kind")) {
                "command" -> ChatToolKind.Command
                "read" -> ChatToolKind.Read
                "edit" -> ChatToolKind.Edit
                "search" -> ChatToolKind.Search
                "other" -> ChatToolKind.Other
                else -> throw IllegalArgumentException("Invalid tool type")
            }
            val timestamp = row.getAsJsonPrimitive("at").also { require(it.isNumber) }
            ChatToolEvent(id, kind, timestamp.asString.toLong().also { require(it in 0..9007199254740991L) })
        }.also { require(it.distinctBy(ChatToolEvent::id).size == it.size) }
    } else emptyList()
    return LanHistory(messages, before, activity)
}

// Retain only contiguous pages. A burst larger than a full page needs a fresh paging cursor.
internal fun LanHistory.merge(page: LanHistory, older: Boolean): LanHistory {
    fun mergeActivity(earlier: List<ChatToolEvent>, later: List<ChatToolEvent>) =
        (earlier + later).distinctBy(ChatToolEvent::id).takeLast(CHAT_ACTIVITY_LIMIT)
    if (older) return LanHistory((page.messages + messages).distinctBy { it.id }, page.before, mergeActivity(page.activity, activity))
    val start = messages.indexOfFirst { it.id == page.messages.firstOrNull()?.id }
    if (start < 0 || page.before == null) return page
    return LanHistory((messages.take(start) + page.messages).distinctBy { it.id }, before, mergeActivity(activity, page.activity))
}

internal class ChatDrafts {
    private class Draft(val epoch: String?, val text: String)
    private val values = mutableStateMapOf<Pair<String, String>, Draft>()
    private var hidden by mutableStateOf(emptySet<String>())

    operator fun get(row: SessionRow): String {
        if (row.chat != "write" || row.deviceId in hidden) return ""
        return values[row.deviceId to row.id]?.takeIf { it.epoch == row.chatEpoch }?.text.orEmpty()
    }

    operator fun set(row: SessionRow, text: String) {
        val key = row.deviceId to row.id
        if (row.deviceId in hidden || row.chat != "write" || text.length > 4000) return
        if (values[key]?.let { it.epoch != row.chatEpoch } == true) return
        if (text.isEmpty()) values.remove(key) else values[key] = Draft(row.chatEpoch, text)
    }

    fun retain(rows: List<SessionRow>, suspended: Set<String> = emptySet()) {
        hidden = suspended
        val live = rows.filter { it.chat == "write" }.associateBy { it.deviceId to it.id }
        for ((key, draft) in values.toMap()) {
            if (key.first in suspended && draft.epoch != null) continue
            val current = live[key]
            if (current == null || draft.epoch != current.chatEpoch) values.remove(key)
        }
    }
}

internal interface ChatTransport {
    fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String? = null): LanHistory
    fun historyThroughRelay(peer: LanCredentials, sessionId: String, chatEpoch: String, before: String?,
        relay: RelayEndpoint): LanHistory = throw LanFailure("denied")
    fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String
    fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String
    fun sendThroughRelay(peer: LanCredentials, sessionId: String, chatEpoch: String, operationId: String,
        text: String, relay: RelayEndpoint): String = throw LanFailure("denied")
    fun resultThroughRelay(peer: LanCredentials, sessionId: String, chatEpoch: String, operationId: String,
        relay: RelayEndpoint): String = throw LanFailure("denied")
}

// All controllers in one application must serialize the entire read/modify/write cycle.
internal class ReceiptLedger(private val store: ReceiptStore) {
    private val lock = Mutex()
    private var pending by mutableStateOf<Map<Pair<String, String>, String>>(emptyMap())
    private var ready = false

    // Never leave a committed disk snapshot out of sync with memory on dialog cancellation.
    suspend fun update(change: (Map<Pair<String, String>, String>) -> Map<Pair<String, String>, String>) {
        lock.withLock {
            if (!ready) throw LanFailure("storage")
            val next = change(pending)
            if (next == pending) return
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) {
                    try { store.save(next) } catch (_: Exception) { throw LanFailure("storage") }
                }
                pending = next
            }
        }
    }

    suspend fun restore(pins: Set<String>) = lock.withLock {
        if (ready) return@withLock
        pending = withContext(Dispatchers.IO) {
            val saved = store.load()
            val kept = saved.filterKeys { it.first in pins }
            if (kept != saved) store.save(kept)
            kept
        }
        ready = true
    }

    fun pending(row: SessionRow) = pending[row.deviceId to row.id]

    fun canEdit(row: SessionRow) = ready && pending(row) == null
}

internal class LanChat(
    private val client: ChatTransport,
    private val ledger: ReceiptLedger,
    private val relayFor: (LanCredentials) -> RelayPath? = { null },
    private val authorize: (SessionRow, Boolean) -> LanCredentials?
) {
    val drafts = ChatDrafts()
    suspend fun restore(pins: Set<String>) = ledger.restore(pins)

    suspend fun forget(deviceId: String) = ledger.update { entries -> entries.filterKeys { it.first != deviceId } }

    private fun writableRoute(row: SessionRow, peer: LanCredentials, route: RelayPath?) =
        authorize(row, true) === peer && relayFor(peer) === route

    private suspend fun <T> call(row: SessionRow, peer: LanCredentials, route: RelayPath?, block: (RelayEndpoint?) -> T): T {
        if (!writableRoute(row, peer, route)) throw LanFailure("denied")
        val endpoint = route?.endpointFor(peer)
        val response = withContext(Dispatchers.IO) {
            if (relayFor(peer) !== route) throw LanFailure("denied")
            block(endpoint)
        }
        if (!writableRoute(row, peer, route)) throw LanFailure("denied")
        return response
    }

    fun usesRelay(row: SessionRow) = authorize(row, false)?.let(relayFor) != null

    suspend fun history(row: SessionRow, before: String?): LanHistory {
        val peer = authorize(row, false) ?: throw LanFailure("denied")
        val route = relayFor(peer)
        val result = withContext(Dispatchers.IO) {
            if (route == null) client.history(peer, row.id, row.chatEpoch, before)
            else {
                val epoch = row.chatEpoch?.takeIf(messageId::matches) ?: throw LanFailure("denied")
                client.historyThroughRelay(peer, row.id, epoch, before, route.endpointFor(peer))
            }
        }
        if (authorize(row, false) !== peer || relayFor(peer) !== route) throw LanFailure("denied")
        return result
    }

    fun pending(row: SessionRow) = ledger.pending(row)

    // The UI verifies the live viewport and window. Reparse the original message
    // here so a caller cannot substitute rendered spans or a different block type.
    fun insertCodeQuote(row: SessionRow, message: LanMessage, blockIndex: Int, label: String): DraftInsertResult {
        val unavailable = DraftInsertResult.Unavailable
        if (message.role != "assistant" || message.truncated || label.isBlank()) return unavailable
        val block = parseChatMarkdown(message.text).getOrNull(blockIndex) ?: return unavailable
        if (!block.quotable || block.kind != ChatBlockKind.Code) return unavailable
        return insertInDraft(row) { original -> quotedDraft(original, label, block.spans.single().text) }
    }

    fun insertProjectReference(row: SessionRow, input: String, label: String): DraftInsertResult {
        val path = projectRelativePath(input) ?: return DraftInsertResult.Unavailable
        if (label.isBlank()) return DraftInsertResult.Unavailable
        return insertInDraft(row) { original ->
            if (original.isEmpty()) "$label $path" else "$original\n\n$label $path"
        }
    }

    fun insertVoiceDraft(row: SessionRow, transcript: String): DraftInsertResult {
        if (transcript.length > 4000) return DraftInsertResult.TooLong
        if (!canSendText(transcript)) return DraftInsertResult.Unavailable
        return insertInDraft(row) { original ->
            if (original.isEmpty()) transcript else "$original\n\n$transcript"
        }
    }

    private fun insertInDraft(row: SessionRow, append: (String) -> String): DraftInsertResult {
        val unavailable = DraftInsertResult.Unavailable
        if (row.chat != "write" || row.activity == "attention" || !messageId.matches(row.chatEpoch.orEmpty()) ||
            !ledger.canEdit(row)) return unavailable
        val peer = authorize(row, true) ?: return unavailable
        if (peer.pin != row.deviceId) return unavailable
        val original = drafts[row]
        val next = append(original)
        if (next.length > 4000) return DraftInsertResult.TooLong
        if (!canSendText(next) || authorize(row, true) !== peer || !ledger.canEdit(row) ||
            drafts[row] != original) return unavailable
        drafts[row] = next
        return if (drafts[row] == next) DraftInsertResult.Inserted else unavailable
    }

    suspend fun acknowledge(row: SessionRow, op: String) {
        ledger.update { entries ->
            require(row.chat == "write" && pending(row) == op && authorize(row, true) != null)
            entries - (row.deviceId to row.id)
        }
    }

    suspend fun submit(row: SessionRow): String {
        val text = drafts[row]
        val peer = requireNotNull(authorize(row, true))
        val route = relayFor(peer)
        require(canSendText(text) && row.activity != "attention")
        val op = UUID.randomUUID().toString().replace("-", "")
        ledger.update { entries ->
            require(pending(row) == null && writableRoute(row, peer, route) && drafts[row] == text)
            entries + ((row.deviceId to row.id) to op)
        }
        val context = currentCoroutineContext()
        if (!context.isActive || !writableRoute(row, peer, route) || drafts[row] != text || pending(row) != op) {
            // No transport call has started. A cancelled preflight must not orphan a lookup.
            withContext(NonCancellable) { discard(row, op) }
            context.ensureActive()
            throw LanFailure("denied")
        }
        drafts[row] = ""
        val status = try {
            call(row, peer, route) { endpoint ->
                if (endpoint == null) client.send(peer, row.id, row.chatEpoch, op, text)
                else client.sendThroughRelay(peer, row.id, row.chatEpoch ?: throw LanFailure("denied"), op, text, endpoint)
            }
        } catch (failure: IOException) {
            if ((failure as? LanFailure)?.reason != "busy") return "unknown"
            finish(row, peer, route, op, "failed", text)
            throw failure
        }
        return finish(row, peer, route, op, status, text)
    }

    suspend fun check(row: SessionRow): String {
        val op = pending(row) ?: return "unknown"
        val peer = requireNotNull(authorize(row, true))
        val route = relayFor(peer)
        require(row.chat == "write")
        val status = call(row, peer, route) { endpoint ->
            if (endpoint == null) client.result(peer, row.id, row.chatEpoch, op)
            else client.resultThroughRelay(peer, row.id, row.chatEpoch ?: throw LanFailure("denied"), op, endpoint)
        }
        return finish(row, peer, route, op, status)
    }

    private suspend fun discard(row: SessionRow, op: String) {
        ledger.update { if (pending(row) == op) it - (row.deviceId to row.id) else it }
    }

    private suspend fun finish(row: SessionRow, peer: LanCredentials, route: RelayPath?, op: String, status: String,
                               text: String? = null): String {
        if (status == "unknown" || pending(row) != op) return "unknown"
        ledger.update {
            if (pending(row) != op || !writableRoute(row, peer, route)) throw LanFailure("denied")
            it - (row.deviceId to row.id)
        }
        if (!writableRoute(row, peer, route)) return "unknown"
        if (status == "failed" && text != null && drafts[row].isEmpty()) drafts[row] = text
        return status
    }
}
