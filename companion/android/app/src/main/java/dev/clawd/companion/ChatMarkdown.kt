package dev.clawd.companion

internal enum class ChatBlockKind { Paragraph, Heading, ListItem, Quote, Code }
internal enum class ChatSpanKind { Plain, Bold, InlineCode }
internal data class ChatSpan(val text: String, val kind: ChatSpanKind = ChatSpanKind.Plain)
internal data class ChatBlock(
    val kind: ChatBlockKind,
    val spans: List<ChatSpan>,
    val level: Int = 0,
    val language: String = "",
    val quotable: Boolean = false
)

// Small display-only subset. Do not interpret destinations, HTML or nested syntax.
private val heading = Regex("""^ {0,3}(#{1,6})[ \t]+(?=\S)""")
private val listItem = Regex("""^ {0,3}(?:[-*+]|[0-9]{1,9}[.)])[ \t]+(?=\S)""")
private val quote = Regex("""^ {0,3}>[ \t]?(?=\S)""")
private val fence = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")
private val inline = Regex("""(?<![*\\])\*\*([^*\n]+)(?<!\\)\*\*(?!\*)|(?<![`\\])`([^`\n]+)(?<!\\)`(?!`)""")

private fun inlineSpans(text: String): List<ChatSpan> {
    if ("](" in text || '<' in text) return listOf(ChatSpan(text))
    val spans = mutableListOf<ChatSpan>()
    var offset = 0
    for (match in inline.findAll(text)) {
        if (match.range.first > offset) spans += ChatSpan(text.substring(offset, match.range.first))
        val bold = match.groups[1]
        spans += if (bold != null) ChatSpan(bold.value, ChatSpanKind.Bold)
            else ChatSpan(match.groupValues[2], ChatSpanKind.InlineCode)
        offset = match.range.last + 1
    }
    if (offset < text.length || spans.isEmpty()) spans += ChatSpan(text.substring(offset))
    return spans
}

internal fun parseChatMarkdown(text: String): List<ChatBlock> {
    fun original() = listOf(ChatBlock(ChatBlockKind.Paragraph, listOf(ChatSpan(text))))
    if (text.length > 4096) return original()
    val lines = text.lines()
    val result = mutableListOf<ChatBlock>()
    val paragraph = mutableListOf<String>()
    fun flush() {
        if (paragraph.isEmpty()) return
        result += ChatBlock(ChatBlockKind.Paragraph, inlineSpans(paragraph.joinToString("\n")))
        paragraph.clear()
    }
    var index = 0
    while (index < lines.size) {
        val line = lines[index++]
        val opening = fence.matchEntire(line)
        val title = heading.find(line)
        val prefix = quote.find(line)
        when {
            opening != null -> {
                flush()
                val marker = opening.groupValues[1]
                val info = opening.groupValues[2].trim()
                if (marker.first() == '`' && '`' in info) return original()
                val code = mutableListOf<String>()
                var closed = false
                while (index < lines.size) {
                    val content = lines[index++]
                    val closing = fence.matchEntire(content)
                    if (closing != null && closing.groupValues[1].startsWith(marker) &&
                        closing.groupValues[2].isBlank()) {
                        closed = true
                        break
                    }
                    code += content
                }
                val body = code.joinToString("\n")
                result += ChatBlock(ChatBlockKind.Code, listOf(ChatSpan(body)), language = info,
                    quotable = closed && body.isNotBlank())
            }
            title != null -> {
                flush()
                result += ChatBlock(ChatBlockKind.Heading, inlineSpans(line.drop(title.value.length)),
                    level = title.groupValues[1].length)
            }
            prefix != null -> {
                flush()
                result += ChatBlock(ChatBlockKind.Quote, inlineSpans(line.drop(prefix.value.length)))
            }
            listItem.containsMatchIn(line) -> {
                flush()
                result += ChatBlock(ChatBlockKind.ListItem, inlineSpans(line))
            }
            line.isBlank() -> flush()
            else -> paragraph += line
        }
        if (result.size > 64) return original()
    }
    flush()
    if (result.isEmpty() || result.size > 64 || result.sumOf { it.spans.size } > 256) return original()
    return result
}
