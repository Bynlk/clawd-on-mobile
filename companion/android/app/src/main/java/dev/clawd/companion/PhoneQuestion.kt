package dev.clawd.companion

import com.google.gson.JsonObject

internal val questionId = Regex("^[0-9a-f]{32}$")
private val sessionId = Regex("^[0-9a-f]{64}$")

internal class QuestionOption(val label: String, val description: String?)
internal enum class DecisionKind { Question, ReadApproval }

internal class PhoneQuestion(
    val id: String, val sessionCode: String, val question: String, val options: List<QuestionOption>,
    val kind: DecisionKind = DecisionKind.Question,
    val multiple: Boolean = false,
) {
    val choices get() = if (kind == DecisionKind.ReadApproval) 2 else options.size
    fun matches(other: PhoneQuestion): Boolean =
        kind == other.kind && multiple == other.multiple && id == other.id &&
            sessionCode == other.sessionCode && question == other.question &&
            options.size == other.options.size &&
            options.zip(other.options).all { (left, right) ->
                left.label == right.label && left.description == right.description
            }
}

internal enum class QuestionAnswer { Accepted, Unknown, Unavailable }

internal fun parsePhoneQuestions(envelope: JsonObject, varied: Boolean = false): List<PhoneQuestion> {
    val items = envelope.getAsJsonArray("items")
    require(items.size() <= 32)
    val ids = mutableSetOf<String>()
    return items.map { item ->
        val obj = item.asJsonObject
        val id = obj.questionText("id", 32)
        val session = obj.questionText("sessionId", 64)
        require(questionId.matches(id) && ids.add(id) && sessionId.matches(session))
        val question = obj.questionText("question", 400)
        val multiple = if (varied) obj.getAsJsonPrimitive("multiple").also { require(it.isBoolean) }.asBoolean else false
        val options = obj.getAsJsonArray("options")
        require(options.size() in 2..8)
        val labels = mutableSetOf<String>()
        PhoneQuestion(id, session.take(8), question, options.map { option ->
            val value = option.asJsonObject
            val label = value.questionText("label", 100)
            require(labels.add(label) && (!multiple || ',' !in label))
            QuestionOption(label, if (value.has("description")) value.questionText("description", 240) else null)
        }, multiple = multiple)
    }
}

internal fun parsePhoneReadApprovals(envelope: JsonObject): List<PhoneQuestion> {
    val items = envelope.getAsJsonArray("items")
    val ids = mutableSetOf<String>()
    require(items.size() <= 32)
    return items.map {
        val row = it.asJsonObject
        require(row.keySet() == setOf("id", "sessionId", "path", "tool"))
        val id = row.questionText("id", 32)
        val session = row.questionText("sessionId", 64)
        require(questionId.matches(id) && ids.add(id) && sessionId.matches(session) && row.questionText("tool", 4) == "Read")
        val path = row.questionText("path", 240)
        require(path.split("/").all { approvalPathSegment.matches(it) })
        PhoneQuestion(id, session.take(8), path, emptyList(), DecisionKind.ReadApproval)
    }
}

private val approvalPathSegment = Regex("""[\p{L}\p{N}][\p{L}\p{N} _.-]*""")

private fun JsonObject.questionText(field: String, max: Int): String {
    val primitive = getAsJsonPrimitive(field)
    require(primitive.isString)
    return primitive.asString.also {
        require(it.isNotBlank() && it == it.trim() && it.length <= max)
        for (offset in it.indices) {
            val char = it[offset]
            if (Character.isLowSurrogate(char) && offset > 0 && Character.isHighSurrogate(it[offset - 1])) continue
            val point = Character.codePointAt(it, offset)
            when (Character.getType(point)) {
                Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.SURROGATE.toInt() ->
                    throw IllegalArgumentException("Invalid question text")
            }
        }
    }
}
