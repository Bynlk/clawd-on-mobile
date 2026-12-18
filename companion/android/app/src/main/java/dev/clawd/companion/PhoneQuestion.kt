package dev.clawd.companion

import com.google.gson.JsonObject

internal val questionId = Regex("^[0-9a-f]{32}$")
private val sessionId = Regex("^[0-9a-f]{64}$")

internal class QuestionOption(val label: String, val description: String?)
internal class PhoneQuestion(val id: String, val sessionCode: String, val question: String, val options: List<QuestionOption>) {
    fun matches(other: PhoneQuestion): Boolean =
        id == other.id && sessionCode == other.sessionCode && question == other.question && options.size == other.options.size &&
            options.zip(other.options).all { (left, right) ->
                left.label == right.label && left.description == right.description
            }
}

internal enum class QuestionAnswer { Accepted, Unknown, Unavailable }

internal fun parsePhoneQuestions(envelope: JsonObject): List<PhoneQuestion> {
    val items = envelope.getAsJsonArray("items")
    require(items.size() <= 32)
    val ids = mutableSetOf<String>()
    return items.map { item ->
        val obj = item.asJsonObject
        val id = obj.questionText("id", 32)
        val session = obj.questionText("sessionId", 64)
        require(questionId.matches(id) && ids.add(id) && sessionId.matches(session))
        val question = obj.questionText("question", 400)
        val options = obj.getAsJsonArray("options")
        require(options.size() in 2..8)
        val labels = mutableSetOf<String>()
        PhoneQuestion(id, session.take(8), question, options.map { option ->
            val value = option.asJsonObject
            val label = value.questionText("label", 100)
            require(labels.add(label))
            QuestionOption(label, if (value.has("description")) value.questionText("description", 240) else null)
        })
    }
}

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
