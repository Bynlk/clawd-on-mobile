package dev.clawd.companion

import com.google.gson.JsonObject
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.util.Timer
import kotlin.concurrent.schedule

internal enum class LanStatus { Online, Connecting, Offline, Revoked, Untrusted }

// Keep the body out of generated toString() output, including nested UI state.
internal class LanReply(
    val sessionId: String, val text: String, val truncated: Boolean,
    val updatedAtMillis: Long, val expires: Long
)

internal fun JsonObject.addChatEpoch(epoch: String?) {
    if (epoch == null) return
    require(messageId.matches(epoch))
    addProperty("chatEpoch", epoch)
}

internal data class LanSession(
    val id: String, val agent: String, val project: String, val title: String, val updatedAtMillis: Long,
    val activity: String? = null, val reply: LanReply? = null, val chat: String? = null, val chatEpoch: String? = null
)

internal data class LanDevice(
    val id: String, val name: String, val host: String,
    val status: LanStatus = LanStatus.Connecting,
    val allowed: Boolean = false, val sessions: List<LanSession> = emptyList(), val code: String = "",
    val transportLost: Boolean = false,
    // Local receipt time only. Never read from the wire or persisted with credentials.
    val summaryReadAtMillis: Long? = null,
    val summaryDenied: Boolean = false,
    val relayed: Boolean = false,
    val relayCanWrite: Boolean = false,
    val decisionEpoch: String? = null,
)

internal class LanInvite(
    val host: String, val port: Int, val pin: String, val name: String, val token: String, val expires: Long
) {
    fun credentials(): LanCredentials {
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return LanCredentials(host, port, pin, name, secret.hex())
    }
}

internal class LanCredentials(
    val host: String, val port: Int, val pin: String, val name: String, val key: String,
    val rememberedRelay: RelayEndpoint? = null,
) {
    fun withRelay(endpoint: RelayEndpoint?) = LanCredentials(host, port, pin, name, key, endpoint)

    fun samePairing(other: LanCredentials) =
        pin == other.pin && key == other.key && host == other.host && port == other.port

    fun device(status: LanStatus = LanStatus.Connecting): LanDevice {
        val code = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8)).hex().take(12)
        return LanDevice(pin, name, host, status, code = code)
    }
}

internal class LanFailure(val reason: String) : IOException(reason)
internal class LanReconnect(val credentials: LanCredentials, val allowed: Boolean)

internal fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
private val activityCodes = setOf("running", "interrupted", "idle", "attention", "done")
private val hex64 = Regex("[0-9a-f]{64}")
private val unsafe = Regex("""[\\/\p{Cc}\p{Cf}]""")
private val replyControl = Regex("""(?![\n\t])[\p{Cc}\p{Cf}]""")
private val sessionId = Regex("[A-Za-z0-9_-]{1,64}")
private const val LIMIT = 65536
private val deadline = Timer("lan-deadline", true)

internal fun JsonObject.string(field: String, max: Int): String {
    val value = getAsJsonPrimitive(field)
    require(value.isString)
    return value.asString.also { require(it.isNotBlank() && it.length <= max && !unsafe.containsMatchIn(it)) }
}

private fun JsonObject.number(field: String): Long {
    val value = getAsJsonPrimitive(field)
    require(value.isNumber)
    return value.asString.toLong()
}

// A malformed optional share does not invalidate independent, authorized summaries.
internal fun authorizedReply(obj: JsonObject, sessions: List<LanSession>, now: Long): LanReply? {
    if (!obj.has("reply")) return null
    return try {
        val allowed = obj.getAsJsonPrimitive("allowed")
        if (!allowed.isBoolean || !allowed.asBoolean) return null
        val value = obj.getAsJsonObject("reply")
        val id = value.string("sessionId", 64)
        if (sessions.none { it.id == id }) return null
        val expires = value.number("expires")
        if (expires <= now || expires > now + 300_000L) return null
        val updated = value.number("updatedAtMillis")
        if (updated !in 0..9007199254740991L) return null
        val truncated = value.getAsJsonPrimitive("truncated")
        val body = value.getAsJsonPrimitive("text")
        if (!truncated.isBoolean || !body.isString) return null
        val text = body.asString
        if (text.isBlank() || text.length > 2048 || replyControl.containsMatchIn(text))
            return null
        text.encodeToByteArray(throwOnInvalidSequence = true)
        LanReply(id, text, truncated.asBoolean, updated, expires)
    } catch (_: RuntimeException) {
        null
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    }
}

internal class LanClient(private val allowLoopback: Boolean = false) : ChatTransport {
    internal fun validateSaved(peers: List<LanCredentials>): List<LanCredentials> {
        val pins = mutableSetOf<String>()
        peers.forEach { peer ->
            address(peer.host)
            require(peer.port in 1..65535)
            require(hex64.matches(peer.pin) && pins.add(peer.pin) && hex64.matches(peer.key))
            require(peer.name.isNotBlank() && peer.name.length <= 64 && !unsafe.containsMatchIn(peer.name))
            peer.rememberedRelay?.validate()
        }
        return peers
    }

    // Never resolve scanner input through DNS, including ambiguous short and octal forms.
    private fun address(host: String): InetAddress {
        val octets = host.split('.').map {
            val n = it.toInt()
            require(n in 0..255 && n.toString() == it)
            n
        }
        require(octets.size == 4)
        val ip = InetAddress.getByAddress(octets.map { it.toByte() }.toByteArray())
        require(ip.isSiteLocalAddress || (allowLoopback && host == "127.0.0.1"))
        return ip
    }

    fun parse(raw: String): LanInvite {
        try {
            require(raw.length in 1..2048)
            val obj = JsonObject()
            JsonReader(raw.reader()).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    val field = reader.nextName()
                    require(!obj.has(field))
                    when (field) {
                        "host", "name", "pin", "token" -> {
                            require(reader.peek() == JsonToken.STRING)
                            obj.addProperty(field, reader.nextString())
                        }
                        "port", "expires", "v" -> {
                            require(reader.peek() == JsonToken.NUMBER)
                            obj.addProperty(field, reader.nextString().toLong())
                        }
                        else -> throw LanFailure("invalid")
                    }
                }
                reader.endObject()
                require(reader.peek() == JsonToken.END_DOCUMENT)
            }
            if (obj.number("v") != 1L) throw LanFailure("version")
            val invite = LanInvite(
                obj.string("host", 15).also { address(it) },
                obj.number("port").also { require(it in 1..65535L) }.toInt(),
                obj.string("pin", 64).also { require(hex64.matches(it)) },
                obj.string("name", 64),
                obj.string("token", 64).also { require(hex64.matches(it)) },
                obj.number("expires")
            )
            if (invite.expires <= System.currentTimeMillis()) throw LanFailure("expired")
            return invite
        } catch (_: RuntimeException) {
            throw LanFailure("invalid")
        } catch (_: com.google.gson.stream.MalformedJsonException) {
            throw LanFailure("invalid")
        } catch (_: java.io.EOFException) {
            throw LanFailure("invalid")
        }
    }

    fun pair(peer: LanCredentials, invite: LanInvite, phone: String): LanDevice {
        require(peer.host == invite.host && peer.port == invite.port && peer.pin == invite.pin)
        if (invite.expires <= System.currentTimeMillis()) throw LanFailure("expired")
        return exchange(peer, "pair", invite.token, phone)
    }

    fun sync(peer: LanCredentials) = exchange(peer, "sync")

    fun takeRelayProfile(peer: LanCredentials): RelayImport {
        val response = transmit(peer, directRequest(peer, "takeRelayProfile"))
        require(response.keySet() == setOf("v", "ok", "profile"))
        return parseRelayImport(response.getAsJsonObject("profile").toString()).also { require(it.desktopPin == peer.pin) }
    }

    internal fun syncThroughRelay(peer: LanCredentials, relay: RelayEndpoint): LanDevice {
        validateSaved(listOf(peer))
        for (operation in listOf("syncInteractive", "syncHistory")) {
            try {
                val snapshot = exchange(peer, operation, relay = relay)
                val writable = operation == "syncInteractive" && snapshot.sessions.any {
                    it.chat == "write" && it.chatEpoch != null
                }
                return snapshot.copy(relayed = true, relayCanWrite = writable)
            } catch (e: LanFailure) {
                if (e.reason != "denied") throw e
            }
        }
        return exchange(peer, "sync", relay = relay).copy(relayed = true)
    }

    // This operation neither reads sessions nor refreshes the foreground chat lease.
    fun petState(peer: LanCredentials): String = parsePetState(transmit(peer, JsonObject().apply {
        addProperty("v", 1)
        addProperty("op", "pet")
        addProperty("key", peer.key)
    }))

    fun noticeState(peer: LanCredentials, path: RelayPath? = null): BackgroundNoticeState = parseBackgroundNoticeState(transmit(peer,
        JsonObject().apply {
            addProperty("v", 1)
            addProperty("op", "noticeState")
            addProperty("key", peer.key)
        }, path?.endpointFor(peer)))

    fun decisionNoticeState(peer: LanCredentials, path: RelayPath? = null): String? =
        noticeToken(transmit(peer, directRequest(peer, "decisionNoticeState"), path?.endpointFor(peer)))

    fun claudeNoticeState(peer: LanCredentials): String? =
        noticeToken(transmit(peer, directRequest(peer, "claudeNoticeState")))

    private fun noticeToken(result: JsonObject): String? {
        require(result.keySet() == setOf("v", "ok", "pending"))
        return result.get("pending").takeUnless { it.isJsonNull }?.let {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isString && questionId.matches(it.asString))
            it.asString
        }
    }

    fun questions(peer: LanCredentials, kind: DecisionKind = DecisionKind.Question,
        route: DecisionRoute? = null): List<PhoneQuestion> = when (kind) {
        DecisionKind.Question -> {
            try {
                parsePhoneQuestions(decision(peer, "questionForms", route), varied = true, forms = true)
            } catch (error: LanFailure) {
                if (route != null || error.reason != "invalid") throw error
                try {
                    parsePhoneQuestions(transmit(peer, directRequest(peer, "questionsV2")), varied = true)
                } catch (legacy: LanFailure) {
                    if (legacy.reason != "invalid") throw legacy
                    parsePhoneQuestions(transmit(peer, directRequest(peer, "questions")))
                }
            }
        }
        DecisionKind.ReadApproval -> parsePhoneReadApprovals(decision(peer, "readApprovals", route))
        DecisionKind.CommandApproval -> parsePhoneCommandApprovals(decision(peer, "commandApprovals", route))
    }

    fun answerQuestion(peer: LanCredentials, id: String, choice: Int,
        kind: DecisionKind = DecisionKind.Question, multiple: Boolean = false, custom: String? = null,
        route: DecisionRoute? = null): QuestionAnswer {
        val operation = when {
            kind == DecisionKind.ReadApproval -> "answerReadApproval"
            kind == DecisionKind.CommandApproval -> "answerCommandApproval"
            custom != null -> "answerQuestionText"
            multiple -> "answerMultiQuestion"
            else -> "answerQuestion"
        }
        val allowed = when (operation) {
            "answerReadApproval", "answerCommandApproval" -> 0..1
            "answerMultiQuestion" -> 1..255
            "answerQuestionText" -> 0..255
            else -> 0..7
        }
        require(questionId.matches(id) && choice in allowed &&
            ((!multiple && custom == null) || kind == DecisionKind.Question))
        val response = decision(peer, operation, route) {
            addProperty("requestId", id)
            addProperty("choice", choice)
            if (custom != null) addProperty("text", custom)
        }
        return decisionStatus(response)
    }

    fun answerQuestionForm(peer: LanCredentials, id: String, answers: List<FormAnswer>, route: DecisionRoute? = null): QuestionAnswer {
        require(questionId.matches(id) && answers.size in 2..4)
        val response = decision(peer, "answerQuestionForm", route) {
            addProperty("requestId", id)
            add("answers", JsonArray().apply {
                answers.forEach { answer ->
                    add(JsonObject().apply {
                        addProperty("mask", answer.mask)
                        answer.text?.let { addProperty("text", it) }
                    })
                }
            })
        }
        return decisionStatus(response)
    }

    private fun decision(peer: LanCredentials, operation: String, route: DecisionRoute?,
        populate: JsonObject.() -> Unit = {}): JsonObject {
        val request = directRequest(peer, operation).apply(populate)
        if (route != null) {
            require(operation in setOf("questionForms", "answerQuestion", "answerQuestionText", "answerQuestionForm",
                "commandApprovals", "answerCommandApproval"))
            request.addProperty("decisionEpoch", route.epoch)
        }
        return transmit(peer, request, route?.path?.endpointFor(peer))
    }

    private fun decisionStatus(response: JsonObject) =
        if (response.get("status")?.toString() == "\"accepted\"") QuestionAnswer.Accepted else QuestionAnswer.Unknown

    private fun directRequest(peer: LanCredentials, operation: String) = JsonObject().apply {
        addProperty("v", 1)
        addProperty("op", operation)
        addProperty("key", peer.key)
    }

    // A replacement address never authorizes a new phone or replaces the trusted identity.
    fun reconnect(peer: LanCredentials, invite: LanInvite): LanReconnect {
        if (invite.pin != peer.pin) throw LanFailure("untrusted")
        if (invite.expires <= System.currentTimeMillis()) throw LanFailure("expired")
        val next = LanCredentials(invite.host, invite.port, peer.pin, peer.name, peer.key)
        return LanReconnect(next, sync(next).allowed)
    }
    fun forget(peer: LanCredentials) = exchange(peer, "forget")

    private fun exchange(peer: LanCredentials, op: String, token: String? = null, phone: String? = null,
        relay: RelayEndpoint? = null): LanDevice {
        val request = JsonObject().apply {
            addProperty("v", 1)
            addProperty("op", op)
            addProperty("key", peer.key)
            if (token != null) {
                addProperty("token", token)
                addProperty("name", phone)
            }
        }
        val result = transmit(peer, request, relay)
        if (relay == null) return response(peer, op, result)
        validateRelaySummary(result, history = op == "syncHistory", interactive = op == "syncInteractive")
        return response(peer, op, result).copy(decisionEpoch = result.get("decisionEpoch")?.asString)
    }

    private fun transmit(peer: LanCredentials, request: JsonObject, relay: RelayEndpoint? = null): JsonObject {
        val raw = Socket()
        // Chat RPCs have a 7 s desktop deadline, separate from connecting and TLS.
        val chatRequest = request.get("op").asString in setOf("send", "history", "result")
        val timeout = when {
            chatRequest -> 12000L
            request.get("op").asString == "pet" -> 2500L
            else -> 8000L
        }
        val timer = deadline.schedule(timeout) { runCatching { raw.close() } }
        try {
            raw.use {
                val readTimeout = if (chatRequest) 8000 else 4000
                val transport = relay?.connect(raw, readTimeout) ?: raw.apply {
                    connect(InetSocketAddress(address(peer.host), peer.port), 3000)
                    soTimeout = readTimeout
                }
                transport.use {
                    pinnedTls(transport, peer.host, peer.port, peer.pin).use { tls ->
                        tls.startHandshake()
                        tls.outputStream.write("$request\n".toByteArray())
                        tls.outputStream.flush()
                        val input = tls.inputStream.buffered()
                        val line = ByteArrayOutputStream()
                        while (true) {
                            val b = input.read()
                            if (b == -1) throw IOException()
                            if (b == 10) break
                            if (line.size() >= LIMIT) throw LanFailure("invalid")
                            line.write(b)
                        }
                        return envelope(line.toByteArray().decodeToString(throwOnInvalidSequence = true))
                    }
                }
            }
        } catch (e: javax.net.ssl.SSLException) {
            if (generateSequence<Throwable>(e) { it.cause }.any { it is CertificateException })
                throw LanFailure("untrusted")
            throw e
        } finally {
            timer.cancel()
            deadline.purge()
        }
    }

    private fun envelope(raw: String): JsonObject {
        val obj = JsonParser.parseString(raw).asJsonObject
        if (obj.number("v") != 1L) throw LanFailure("version")
        val ok = obj.getAsJsonPrimitive("ok")
        require(ok.isBoolean)
        if (!ok.asBoolean) {
            val error = obj.string("error", 16)
            throw LanFailure(if (error in listOf("revoked", "expired", "busy", "version", "denied", "offline", "unavailable")) error else "invalid")
        }
        return obj
    }

    private fun chat(peer: LanCredentials, op: String, id: String, chatEpoch: String?, relay: RelayEndpoint? = null,
        fields: JsonObject.() -> Unit): JsonObject {
        require(sessionId.matches(id))
        return transmit(peer, JsonObject().apply {
            addProperty("v", 1)
            addProperty("key", peer.key)
            addProperty("op", op)
            addProperty("sessionId", id)
            addChatEpoch(chatEpoch)
            fields()
        }, relay)
    }

    override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?): LanHistory {
        return try {
            readHistory(peer, sessionId, chatEpoch, before, null, includeActivity = true)
        } catch (error: LanFailure) {
            if (error.reason != "invalid") throw error
            readHistory(peer, sessionId, chatEpoch, before, null)
        }
    }

    override fun historyThroughRelay(peer: LanCredentials, sessionId: String, chatEpoch: String, before: String?,
        relay: RelayEndpoint): LanHistory = readHistory(peer, sessionId, chatEpoch, before, relay)

    private fun readHistory(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?,
        relay: RelayEndpoint?, includeActivity: Boolean = false): LanHistory {
        val obj = chat(peer, "history", sessionId, chatEpoch, relay) {
            if (includeActivity) addProperty("activity", true)
            if (before != null) {
                require(cursor.matches(before))
                addProperty("before", before)
            }
        }
        return parseHistory(obj, includeActivity)
    }

    override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String {
        require(canSendText(text) && messageId.matches(operationId))
        return chat(peer, "send", sessionId, chatEpoch) {
            addProperty("operationId", operationId)
            addProperty("text", text)
        }.receipt()
    }

    override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String {
        require(messageId.matches(operationId))
        return chat(peer, "result", sessionId, chatEpoch) { addProperty("operationId", operationId) }.receipt()
    }

    override fun sendThroughRelay(peer: LanCredentials, sessionId: String, chatEpoch: String, operationId: String,
        text: String, relay: RelayEndpoint): String {
        require(messageId.matches(operationId) && canSendText(text))
        return chat(peer, "send", sessionId, chatEpoch, relay) {
            addProperty("operationId", operationId)
            addProperty("text", text)
        }.receipt()
    }

    override fun resultThroughRelay(peer: LanCredentials, sessionId: String, chatEpoch: String, operationId: String,
        relay: RelayEndpoint): String {
        require(messageId.matches(operationId))
        return chat(peer, "result", sessionId, chatEpoch, relay) { addProperty("operationId", operationId) }.receipt()
    }

    private fun JsonObject.receipt() = string("status", 10).also {
        require(it in setOf("queued", "failed", "unknown"))
    }

    private fun response(peer: LanCredentials, op: String, obj: JsonObject): LanDevice {
        val online = peer.device(LanStatus.Online)
        if (op !in listOf("sync", "syncHistory", "syncInteractive")) return online
        val allowed = obj.get("allowed")
        if (allowed == null || !allowed.isJsonPrimitive || !allowed.asJsonPrimitive.isBoolean || !allowed.asBoolean)
            return online
        val rows = obj.getAsJsonArray("sessions")
        require(rows.size() <= 64)
        val sessions = rows.map {
            val row = it.asJsonObject
            val id = row.string("id", 64)
            val updated = row.number("updatedAtMillis")
            require(sessionId.matches(id) && updated in 0..9007199254740991L)
            val activity = row.get("activity")?.takeIf { value ->
                value.isJsonPrimitive && value.asJsonPrimitive.isString
            }?.asString?.takeIf { it in activityCodes }
            LanSession(id, row.string("agent", 64), row.string("project", 64), row.string("title", 120),
                updated, activity, chat = row.get("chat")?.takeIf { value ->
                    value.isJsonPrimitive && value.asJsonPrimitive.isString
                }?.asString?.takeIf { it == "read" || it == "write" },
                chatEpoch = if (row.has("chatEpoch")) row.string("chatEpoch", 32).also {
                    require(messageId.matches(it))
                } else null)
        }
        require(sessions.map { it.id }.distinct().size == sessions.size)
        val reply = authorizedReply(obj, sessions, System.currentTimeMillis())
        return online.copy(allowed = true, sessions = sessions.map {
            if (reply != null && reply.sessionId == it.id) it.copy(reply = reply) else it
        })
    }
}
