package dev.clawd.companion

import com.google.gson.JsonObject

internal val questionId = Regex("^[0-9a-f]{32}$")
private val sessionId = Regex("^[0-9a-f]{64}$")

internal class QuestionOption(val label: String, val description: String?)
internal enum class DecisionKind { Question, ReadApproval, CommandApproval }

internal class PhoneQuestion(
    val id: String, val sessionCode: String, val question: String, val options: List<QuestionOption>,
    val kind: DecisionKind = DecisionKind.Question,
    val multiple: Boolean = false,
    val freeText: Boolean = false,
    val followUps: List<PhoneQuestion> = emptyList(),
    val agent: String = "Claude Code",
) {
    internal var access: LanController.QuestionAccess? = null
    val choices get() = if (kind == DecisionKind.Question) options.size else 2
    val prompts get() = listOf(this) + followUps
    fun matches(other: PhoneQuestion): Boolean =
        access == other.access && kind == other.kind && agent == other.agent && multiple == other.multiple && freeText == other.freeText && id == other.id &&
            sessionCode == other.sessionCode && question == other.question &&
            options.size == other.options.size &&
            options.zip(other.options).all { (left, right) ->
                left.label == right.label && left.description == right.description
            } && followUps.size == other.followUps.size && followUps.zip(other.followUps).all { (left, right) -> left.matches(right) }
}

internal enum class QuestionAnswer { Accepted, Unknown, Unavailable }

internal fun parsePhoneQuestions(envelope: JsonObject, varied: Boolean = false, forms: Boolean = false): List<PhoneQuestion> {
    val items = envelope.getAsJsonArray("items")
    require(items.size() <= 32)
    val ids = mutableSetOf<String>()
    return items.map { item ->
        val obj = item.asJsonObject
        val id = obj.questionText("id", 32)
        val session = obj.questionText("sessionId", 64)
        require(questionId.matches(id) && ids.add(id) && sessionId.matches(session))
        if (forms && obj.has("prompts")) {
            val prompts = obj.getAsJsonArray("prompts")
            require(prompts.size() in 2..4)
            val all = prompts.map { readPrompt(it.asJsonObject, id, session.take(8), varied = true) }
            require(all.map { it.question }.distinct().size == all.size)
            val first = all.first()
            PhoneQuestion(id, first.sessionCode, first.question, first.options, multiple = first.multiple,
                freeText = first.freeText, followUps = all.drop(1), agent = first.agent)
        } else readPrompt(obj, id, session.take(8), varied)
    }
}

private fun readPrompt(obj: JsonObject, id: String, sessionCode: String, varied: Boolean): PhoneQuestion {
    val question = obj.questionText("question", 400)
    val multiple = if (varied) obj.getAsJsonPrimitive("multiple").also { require(it.isBoolean) }.asBoolean else false
    val freeText = varied && obj.get("freeText")?.let { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean); it.asBoolean } == true
    val options = obj.getAsJsonArray("options")
    require(options.size() in 2..8)
    val labels = mutableSetOf<String>()
    val choices = options.map { option ->
        val value = option.asJsonObject
        val label = value.questionText("label", 100)
        require(labels.add(label) && (!multiple || ',' !in label))
        QuestionOption(label, if (value.has("description")) value.questionText("description", 240) else null)
    }
    val codex = obj.has("agent") && obj.questionText("agent", 5) == "Codex"
    return PhoneQuestion(id, sessionCode, if (codex) question.removePrefix("Codex · ") else question, choices,
        multiple = multiple, freeText = freeText, agent = if (codex) "Codex" else "Claude Code")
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

internal fun parsePhoneCommandApprovals(envelope: JsonObject): List<PhoneQuestion> {
    val items = envelope.getAsJsonArray("items")
    val ids = mutableSetOf<String>()
    require(items.size() <= 32)
    return items.map {
        val row = it.asJsonObject
        require(row.keySet() == setOf("id", "sessionId", "command", "tool"))
        val id = row.questionText("id", 32)
        val session = row.questionText("sessionId", 64)
        val command = row.questionText("command", 400)
        require(questionId.matches(id) && ids.add(id) && sessionId.matches(session) &&
            row.questionText("tool", 12) == "CodexCommand" && '…' !in command)
        PhoneQuestion(id, session.take(8), command, emptyList(), DecisionKind.CommandApproval, agent = "Codex")
    }
}

private val approvalPathSegment = Regex("""[\p{L}\p{N}][\p{L}\p{N} _.-]*""")

private fun JsonObject.questionText(field: String, max: Int): String {
    val primitive = getAsJsonPrimitive(field)
    require(primitive.isString)
    return primitive.asString.also { require(it.isNotBlank() && it == it.trim() && cleanQuestionText(it, max)) }
}

private fun cleanQuestionText(value: String, max: Int): Boolean {
    if (value.length > max) return false
    for (offset in value.indices) {
        val char = value[offset]
        if (Character.isLowSurrogate(char) && offset > 0 && Character.isHighSurrogate(value[offset - 1])) continue
        when (Character.getType(Character.codePointAt(value, offset))) {
            Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.SURROGATE.toInt() -> return false
        }
    }
    return true
}

internal fun PhoneQuestion.validCustomAnswer(text: String): Boolean = freeText && text.isNotBlank() &&
    cleanQuestionText(text, 400) && (!multiple || ',' !in text) && options.none { it.label == text.trim() }

internal class QuestionDraft(val selected: Set<Int> = emptySet(), val custom: String? = null) {
    fun select(index: Int, multiple: Boolean): QuestionDraft = if (multiple) {
        QuestionDraft(if (index in selected) selected - index else selected + index, custom)
    } else QuestionDraft(setOf(index))

    fun selectCustom(multiple: Boolean): QuestionDraft = when {
        multiple && custom != null -> QuestionDraft(selected)
        multiple -> QuestionDraft(selected, "")
        custom == null -> QuestionDraft(custom = "")
        else -> this
    }

    fun edit(value: String): QuestionDraft = if (custom != null) QuestionDraft(selected, value.take(401)) else this

    fun canSubmit(card: PhoneQuestion) = custom?.let(card::validCustomAnswer) ?: selected.isNotEmpty()

    fun encode(card: PhoneQuestion): FormAnswer? {
        if (!canSubmit(card) || selected.any { it !in 0 until card.choices }) return null
        if (!card.multiple && ((custom != null && selected.isNotEmpty()) || selected.size > 1)) return null
        val mask = selected.fold(0) { flags, index -> flags or (1 shl index) }
        return FormAnswer(mask, custom?.trim())
    }
}

internal class FormAnswer(val mask: Int, val text: String?)
