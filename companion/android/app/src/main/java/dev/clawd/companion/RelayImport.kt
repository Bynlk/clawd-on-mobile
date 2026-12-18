package dev.clawd.companion

import com.google.gson.JsonObject
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

internal class RelayImport(val desktopPin: String, val endpoint: RelayEndpoint)

internal fun parseRelayImport(text: String): RelayImport {
    require(text.length <= 4096)
    val strings = mutableMapOf<String, String>()
    val numbers = mutableMapOf<String, Int>()
    JsonReader(StringReader(text)).use { reader ->
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            require(name !in strings && name !in numbers)
            when (name) {
                "version", "port" -> {
                    require(reader.peek() == JsonToken.NUMBER)
                    numbers[name] = requireNotNull(reader.nextString().toIntOrNull())
                }
                "host", "fingerprint", "route", "dialSecret", "desktopPin" -> {
                    require(reader.peek() == JsonToken.STRING)
                    strings[name] = reader.nextString()
                }
                else -> throw IllegalArgumentException("Unexpected relay field")
            }
        }
        reader.endObject()
        require(reader.peek() == JsonToken.END_DOCUMENT)
    }
    require(numbers["version"] == 1)
    val desktop = strings.getValue("desktopPin")
    require(relayFingerprint.matches(desktop))
    return RelayImport(desktop, RelayEndpoint(strings.getValue("host"), numbers.getValue("port"),
        strings.getValue("fingerprint"), strings.getValue("route"), strings.getValue("dialSecret")))
}

internal fun validateRelaySummary(result: JsonObject, history: Boolean = false, interactive: Boolean = false) {
    require(result.keySet() - "decisionEpoch" == setOf("v", "ok", "name", "sessions", "allowed"))
    val allowed = result.getAsJsonPrimitive("allowed")
    require(allowed.isBoolean)
    if (result.has("decisionEpoch")) {
        require(interactive && allowed.asBoolean && questionId.matches(result.string("decisionEpoch", 32)))
    }
    val sessions = result.getAsJsonArray("sessions")
    require(allowed.asBoolean || sessions.isEmpty)
    val required = setOf("id", "agent", "project", "title", "updatedAtMillis")
    require(sessions.all {
        val row = it.asJsonObject
        val keys = row.keySet() - "activity"
        keys == required || ((history || interactive) && keys == required + setOf("chat", "chatEpoch") &&
            row.string("chat", 5).let { it == "read" || (interactive && it == "write") } &&
            messageId.matches(row.string("chatEpoch", 32)))
    })
}
