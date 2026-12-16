package dev.clawd.companion.protocol

import java.nio.charset.CharacterCodingException

internal const val MAX_OPERATIONS = 256

internal fun validMessage(text: String): Boolean {
    if (text.length > 4096 || '\u0000' in text || text.none { !it.isWhitespace() && it != '\uFEFF' }) return false
    return try {
        text.encodeToByteArray(throwOnInvalidSequence = true).size <= 4096
    } catch (_: CharacterCodingException) {
        false
    }
}

/** Deterministic counterpart of the successful fixture exchanges. No transport or agent. */
internal class LocalPeer(
    private val target: Target,
    private val device: String,
    private val project: String,
    private val now: Long = 1000L,
) {
    private val accepted = mutableMapOf<String, Send>()
    private val events = mutableListOf<Event>()
    private var connected = false
    private var revoked = false
    val deliveries: Int get() = accepted.size

    fun hello(request: Hello): Welcome {
        require(!revoked && request.major == 1 && request.capabilities.containsAll(listOf("read", "send")))
        connected = true
        return Welcome("welcome", 1, 0, 1, "0.1.0", device,
            listOf(Session(target, project, listOf("read", "send"))))
    }

    fun disconnect() { connected = false }

    fun revoke() {
        disconnect()
        revoked = true
        accepted.clear()
        events.clear()
    }

    fun send(request: Send): Receipt {
        require(connected && request.target == target)
        val id = request.operationId
        require(id.matches(Regex("[A-Za-z0-9_-]{1,64}")) && validMessage(request.text))
        val prior = accepted[id]
        if (prior == null) {
            require(accepted.size < MAX_OPERATIONS && request.deadline in (now + 1)..9_007_199_254_740_991L)
            accepted[id] = request
            append(id, "queued")
        } else {
            require(prior.text == request.text && prior.deadline == request.deadline)
        }
        return receipt(id)
    }

    // Only the local demo can progress the simulated computer while the phone is disconnected.
    fun finish(id: String) {
        if (revoked || id !in accepted || receipt(id).status != "queued") return
        append(id, "running")
        append(id, "completed", "hello from " + target.computer)
    }

    fun query(request: Query): Receipt {
        require(connected && request.target == target && request.operationId in accepted)
        return receipt(request.operationId)
    }

    fun replay(request: Replay): Events {
        require(connected && request.target == target && request.after in 0L..events.size.toLong())
        val page = events.drop(request.after.toInt()).take(64)
        return Events("events", target, request.after + page.size, page)
    }

    private fun append(id: String, status: String, reply: String? = null) {
        val seq = events.size + 1L
        events.add(Event("event-$seq", seq, now, id, status, reply))
    }

    private fun receipt(id: String) = Receipt("receipt", target, id, events.last { it.operationId == id }.status)
}
