package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMarkdownTest {
    private fun literal(text: String) = assertEquals(
        listOf(ChatBlock(ChatBlockKind.Paragraph, listOf(ChatSpan(text)))), parseChatMarkdown(text)
    )

    @Test fun mixedBlocksKeepOrderAndOriginalListMarkers() {
        val result = parseChatMarkdown("# Title\n## Part\nText\nnext\n\n- item\n12. next\n> reply")
        assertEquals(listOf(ChatBlockKind.Heading, ChatBlockKind.Heading, ChatBlockKind.Paragraph,
            ChatBlockKind.ListItem, ChatBlockKind.ListItem, ChatBlockKind.Quote), result.map { it.kind })
        assertEquals(listOf("Title", "Part", "Text\nnext", "- item", "12. next", "reply"),
            result.map { it.spans.single().text })
        for (level in 1..6) assertEquals(level, parseChatMarkdown("#".repeat(level) + " Title").single().level)
    }

    @Test fun inlineStylesAreNotParsedInsideCode() {
        assertEquals(listOf(ChatSpan("中 "), ChatSpan("粗体", ChatSpanKind.Bold), ChatSpan(" / "),
            ChatSpan("**raw**", ChatSpanKind.InlineCode), ChatSpan("。")),
            parseChatMarkdown("中 **粗体** / `**raw**`。").single().spans)
    }

    @Test fun codePreservesIndentationBlankLinesAndShorterMarkers() {
        val code = parseChatMarkdown("````kotlin\r\n  val x = 1\r\n\r\n```\r\n\t**text**\r\n`````").single()
        assertEquals(ChatBlockKind.Code, code.kind)
        assertEquals("kotlin", code.language)
        assertEquals(listOf(ChatSpan("  val x = 1\n\n```\n\t**text**")), code.spans)
    }

    @Test fun truncatedFenceAndEmptyCodeRemainReadable() {
        val result = parseChatMarkdown("~~~\n~~~\n```js\n  x\n~~~\n")
        assertEquals(listOf("", "  x\n~~~\n"), result.map { it.spans.single().text })
        assertEquals(listOf(ChatBlockKind.Code, ChatBlockKind.Code), result.map { it.kind })
    }

    @Test fun linksImagesMarkupAndUnclosedInlineTokensAreLiteral() {
        listOf("![**img**](https://example.invalid/x)", "[go](javascript:alert(1))",
            "<script>**a**</script>", "unclosed **bold", "unclosed `x", "####### ordinary",
            "\\`literal`", "```bad`info\ntext", "    # indented", "#not-a-heading").forEach { literal(it) }
    }

    @Test fun escapedClosingMarkersDoNotConsumeLiteralDelimiters() {
        literal("`x\\`")
        literal("**x\\**")
        literal("\\**open** and `missing")
    }

    @Test fun excessiveBlockAndSpanCountsFallBackToOriginal() {
        literal("- line\n".repeat(65))
        literal("**a** ".repeat(160))
        literal("# " + "x".repeat(4095))
        literal("*".repeat(4096))
    }

    @Test fun maximumHistoryLengthAndLongCodeLineRemainIntact() {
        val body = "x".repeat(4092)
        val result = parseChatMarkdown("```\n$body").single()
        assertEquals(ChatBlockKind.Code, result.kind)
        assertEquals(body, result.spans.single().text)
    }
}
