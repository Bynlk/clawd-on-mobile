package dev.clawd.companion.protocol

/** Typed messages for the isolated simulation. No transport or real credentials. */
data class Target(
    val computer: String,
    val environment: String,
    val agent: String,
    val profile: String,
    val session: String,
    val generation: Long,
)

data class Session(val target: Target, val project: String, val capabilities: List<String>)

class Hello {
    val type = "hello"
    val major = 1
    val minor = 0
    val capabilities = listOf("read", "send")
}

data class Welcome(
    val type: String,
    val major: Int,
    val minor: Int,
    val hostApi: Int,
    val pluginVersion: String,
    val device: String,
    val sessions: List<Session>,
)

sealed class Operation(val target: Target, val operationId: String)

class Send internal constructor(target: Target, operationId: String, val deadline: Long, val text: String) :
    Operation(target, operationId) {
    val type = "send"
}

class Query internal constructor(target: Target, operationId: String) : Operation(target, operationId) {
    val type = "query"
}

data class Receipt(val type: String, val target: Target, val operationId: String, val status: String)

class Replay internal constructor(val target: Target, val after: Long) {
    val type = "replay"
}

data class Event(
    val id: String,
    val seq: Long,
    val time: Long,
    val operationId: String,
    val status: String,
    val reply: String? = null,
)

data class Events(val type: String, val target: Target, val cursor: Long, val events: List<Event>)
