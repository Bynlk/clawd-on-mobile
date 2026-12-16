package dev.clawd.companion.protocol

private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
private val idPattern = Regex("[A-Za-z0-9_-]{1,64}")
private val deliveryStates = setOf("queued", "running", "completed", "failed")

private fun canAdvance(previous: String?, next: String): Boolean = when (previous) {
    null, "unknown" -> true
    "queued" -> next in deliveryStates
    "running" -> next in deliveryStates && next != "queued"
    else -> previous == next
}

/** A single simulated peer, driven serially by the caller. Reconnection keeps operation IDs. */
class SimulationClient(private val computer: String, private val device: String) {
    private var handshake: Hello? = null
    private var permissions = emptyMap<Target, Set<String>>()
    private val issued = mutableMapOf<String, Target>()
    private val pending = mutableMapOf<String, Operation>()
    private val statuses = mutableMapOf<String, String>()
    private val requested = mutableMapOf<Target, Replay>()
    private val cursors = mutableMapOf<Target, Long>()
    private val seen = mutableMapOf<Target, MutableSet<String>>()

    init {
        require(idPattern.matches(computer) && idPattern.matches(device))
    }

    fun disconnect() {
        permissions = emptyMap()
        handshake = null
        pending.clear()
        requested.clear()
    }

    fun hello(): Hello {
        disconnect()
        return Hello().also { handshake = it }
    }

    fun accept(request: Hello, response: Welcome) {
        require(handshake === request)
        handshake = null
        require(response.type == "welcome" && response.major == request.major && response.minor == 0)
        require(response.device == device && response.hostApi == 1 && response.pluginVersion.isNotBlank())
        val grants = mutableMapOf<Target, Set<String>>()
        for (session in response.sessions) {
            val target = session.target
            require(target.computer == computer && target.generation in 1..MAX_SAFE_INTEGER)
            require(listOf(target.environment, target.agent, target.profile, target.session).all(idPattern::matches))
            require(session.capabilities.size <= 32 && session.capabilities.all(idPattern::matches))
            require(session.capabilities.distinct().size == session.capabilities.size)
            require(target !in grants)
            grants[target] = session.capabilities.intersect(request.capabilities.toSet())
        }
        permissions = grants
    }

    fun send(target: Target, operationId: String, text: String, deadline: Long, now: Long): Send {
        requireRead(target)
        require("send" in permissions.getValue(target))
        require(idPattern.matches(operationId) && operationId !in issued && issued.size < 256)
        require(now >= 0 && deadline > now && deadline <= MAX_SAFE_INTEGER)
        require(text.length <= 4096 && text.any { !it.isWhitespace() && it != '\uFEFF' } && '\u0000' !in text)
        require(text.encodeToByteArray(throwOnInvalidSequence = true).size <= 4096)
        // Reserve before transport. A missing receipt never restores permission to resend.
        issued[operationId] = target
        return Send(target, operationId, deadline, text).also { pending[operationId] = it }
    }

    fun query(target: Target, operationId: String): Query {
        requireRead(target)
        require(issued[operationId] == target)
        return Query(target, operationId).also { pending[operationId] = it }
    }

    fun accept(request: Operation, receipt: Receipt): String {
        requireRead(request.target)
        require(pending[request.operationId] === request)
        require(receipt.type == "receipt" && receipt.target == request.target)
        require(receipt.operationId == request.operationId)
        require(receipt.status in deliveryStates || (request is Query && receipt.status == "unknown"))
        require(canAdvance(statuses[request.operationId], receipt.status))
        statuses[request.operationId] = receipt.status
        pending.remove(request.operationId)
        return receipt.status
    }

    fun replay(target: Target): Replay {
        requireRead(target)
        return Replay(target, cursors[target] ?: 0L).also { requested[target] = it }
    }

    fun accept(request: Replay, response: Events): List<Event> {
        val target = request.target
        requireRead(target)
        require(requested[target] === request && response.type == "events" && response.target == target)
        require(response.events.size <= 64)
        val history = seen.getOrPut(target) { mutableSetOf() }
        val fresh = mutableSetOf<String>()
        val updates = mutableMapOf<String, String>()
        var cursor = request.after
        for (event in response.events) {
            require(event.seq == ++cursor && event.time in 0..MAX_SAFE_INTEGER)
            require(idPattern.matches(event.id) && event.id !in history && fresh.add(event.id))
            require(idPattern.matches(event.operationId) && event.status in deliveryStates)
            require(issued[event.operationId]?.let { it == target } != false)
            require(event.reply == null || event.status == "completed")
            if (event.operationId in issued) {
                val previous = updates[event.operationId] ?: statuses[event.operationId]
                // History may precede a query result. Never replace a newer observation.
                if (canAdvance(previous, event.status)) updates[event.operationId] = event.status
                else require(canAdvance(event.status, checkNotNull(previous)))
            }
        }
        // A malformed tail must leave the whole batch eligible for a clean replay.
        require(response.cursor == cursor && cursor <= MAX_SAFE_INTEGER)
        history.addAll(fresh)
        statuses.putAll(updates)
        cursors[target] = cursor
        requested.remove(target)
        return response.events.toList()
    }

    private fun requireRead(target: Target) {
        require("read" in permissions[target].orEmpty())
    }
}
