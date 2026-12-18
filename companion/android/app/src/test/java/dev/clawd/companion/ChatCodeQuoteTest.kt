package dev.clawd.companion

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ChatCodeQuoteTest {
    private val row = SessionRow("same", "a", "Studio", "Codex", "project", "title", 0,
        chat = "write", chatEpoch = "a".repeat(32))
    private val other = row.copy(deviceId = "b")
    private val peer = LanCredentials("localhost", 1234, row.deviceId, row.device, "key")
    private val store = TestReceipts()
    private val ledger = ReceiptLedger(store)
    private val transport = object : ChatTransport {
        override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?) = error("history")
        override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String) = error("send")
        override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String) = error("result")
    }
    private var current = row
    private val chat = LanChat(transport, ledger) { target, write -> peer.takeIf { write && target == current } }
    private fun message(text: String, role: String = "assistant", truncated: Boolean = false) =
        LanMessage("c".repeat(32), role, text, 1, truncated)
    private val code = message("~~~\nx\n~~~")
    private fun insert(msg: LanMessage = code, index: Int = 0, target: SessionRow = row) =
        chat.insertCodeQuote(target, msg, index, "代码")
    private fun ready() = runBlocking { chat.restore(setOf(row.deviceId)) }

    @Test fun originalBlockIndexIndentAndEmbeddedFencesArePreserved() {
        ready()
        chat.drafts[row] = "old  \n"
        chat.drafts[other] = "other"
        val body = "  x\t\n\n````\n\ty  \n"
        val msg = message("intro\n~~~js\nfirst\n~~~\n~~~~\n$body\n~~~~")
        assertEquals(DraftInsertResult.Unavailable, insert(msg))
        assertEquals(DraftInsertResult.Inserted, insert(msg, 2))
        assertEquals("old  \n\n\n代码\n`````\n$body\n`````", chat.drafts[row])
        assertEquals("other", chat.drafts[other])
        assertTrue(store.saved.isEmpty())
    }

    @Test fun malformedTruncatedOrNonAssistantCannotInsert() {
        ready()
        chat.drafts[row] = "unchanged"
        for (source in listOf("~~~\nx", "~~~~\nx\n~~~", "~~~\nx\n```", "~~~\nx\n~~~ suffix",
                "~~~\n  \t\n~~~", "inline `code`", "~~~\n" + "x".repeat(4096) + "\n~~~")) {
            assertFalse(parseChatMarkdown(source).any { it.quotable })
            assertEquals(DraftInsertResult.Unavailable, insert(message(source)))
        }
        assertEquals(DraftInsertResult.Unavailable, insert(message(code.text, truncated = true)))
        assertEquals(DraftInsertResult.Unavailable, insert(message(code.text, role = "user")))
        assertEquals(DraftInsertResult.Unavailable, insert(index = -1))
        assertEquals(DraftInsertResult.Unavailable, insert(index = 1))
        assertEquals("unchanged", chat.drafts[row])
    }

    @Test fun limitIncludesLabelSeparatorFencesAndUtf16Pairs() {
        ready()
        val suffix = "\n\n代码\n```\nx\n```"
        val fit = "😀" + "a".repeat(4000 - suffix.length - 2)
        chat.drafts[row] = fit + "z"
        assertEquals(DraftInsertResult.TooLong, insert())
        assertEquals(fit + "z", chat.drafts[row])
        chat.drafts[row] = fit
        assertEquals(DraftInsertResult.Inserted, insert())
        assertEquals(fit + suffix, chat.drafts[row])
        chat.drafts[row] = "x\u0000"
        assertEquals(DraftInsertResult.Unavailable, insert())
        assertEquals("x\u0000", chat.drafts[row])
    }

    @Test fun unauthorizedOrReplacedGrantCannotReviveDraft() {
        ready()
        for (invalid in listOf(row.copy(chat = "read"), row.copy(activity = "attention"), row.copy(chatEpoch = null),
                row.copy(chatEpoch = "x".repeat(32)), other)) {
            current = invalid
            assertEquals(DraftInsertResult.Unavailable, insert(target = invalid))
        }
        current = row
        assertEquals(DraftInsertResult.Inserted, insert())
        chat.drafts.retain(emptyList())
        current = row.copy(chatEpoch = "b".repeat(32))
        assertEquals(DraftInsertResult.Unavailable, insert())
        assertEquals("", chat.drafts[current])
        assertEquals("", chat.drafts[row])
    }

    @Test fun unresolvedReceiptAndSuspendedSourceKeepDraftUntouched() {
        chat.drafts[row] = "unchanged"
        assertEquals(DraftInsertResult.Unavailable, insert())
        ready()
        chat.drafts.retain(emptyList(), setOf(row.deviceId))
        assertEquals(DraftInsertResult.Unavailable, insert())
        chat.drafts.retain(listOf(row))
        runBlocking { ledger.update { mapOf((row.deviceId to row.id) to "f".repeat(32)) } }
        assertEquals(DraftInsertResult.Unavailable, insert())
        assertEquals("unchanged", chat.drafts[row])
    }

    @Test fun grantLostAtFinalCheckCannotWrite() {
        ready()
        var calls = 0
        val interrupted = LanChat(transport, ledger) { _, _ -> if (++calls == 1) peer else null }
        assertEquals(DraftInsertResult.Unavailable, interrupted.insertCodeQuote(row, code, 0, "Code"))
        assertEquals("", interrupted.drafts[row])
    }

    @Test fun laterPollAndPagingDoNotReenableSupersededCode() {
        val edited = message("~~~\nnew\n~~~")
        val tail = LanMessage("tail", "assistant", "after", 2, false)
        val initial = ChatReading(LanHistory(listOf(code, tail), "before"))
        val first = initial.receive(LanHistory(listOf(edited, tail), "cursor"), false, false)
        assertTrue(first.replaced(code))
        val second = first.receive(LanHistory(listOf(tail), "later"), false, false)
        assertTrue(second.replaced(code))
        assertFalse(second.replaced(tail))
        val older = LanMessage("older", "user", "before", 0, false)
        val paged = second.receive(LanHistory(listOf(older), null), true, false)
        assertTrue(paged.replaced(code))
        val refreshed = paged.receive(LanHistory(listOf(edited, tail), null), false, true)
        assertSame(edited, refreshed.history!!.messages.first())
        assertFalse(refreshed.replaced(edited))
    }

    @Test fun followingOverlappingPageKeepsOnlyObsoleteVisibleIdsBlocked() {
        val tail = LanMessage("tail", "assistant", "after", 2, false)
        val initial = ChatReading(LanHistory(listOf(code, tail), null))
        val first = initial.receive(LanHistory(listOf(message("edit")), null), false, false)
        val update = LanMessage("tail", "assistant", "later", 3, false)
        val second = first.receive(LanHistory(listOf(update), "cursor"), false, false).latest()
        assertSame(code, second.history!!.messages.first())
        assertTrue(second.replaced(code))
        assertFalse(second.replaced(update))
        val reset = second.receive(LanHistory(listOf(update), null), false, true)
        assertFalse(reset.replaced(code))
    }
}
