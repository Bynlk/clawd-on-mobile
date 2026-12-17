package dev.clawd.companion

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LanChatTest {
    private val a = SessionRow("id", "one", "PC", "Codex", "p", "title", 0, chat = "write")
    private val b = a.copy(deviceId = "two")
    private val c = a.copy(id = "other")

    @Test fun scopedDraftsArePurgedOnRevocationAndBackground() {
        val drafts = ChatDrafts()
        drafts[a] = "alpha"
        drafts[b] = "beta"
        drafts[c] = "gamma"
        assertEquals("alpha", drafts[a])
        drafts.retain(listOf(a.copy(chat = "read"), b, c))
        assertEquals("", drafts[a])
        assertEquals("beta", drafts[b])
        assertEquals("gamma", drafts[c])
        drafts.retain(emptyList())
        assertEquals("", drafts[c])
        assertEquals("", drafts[b])
    }

    @Test fun utf16AndMessageContract() {
        assertTrue(canSendText("🐾".repeat(2000)))
        assertFalse(canSendText("🐾".repeat(2000) + "a"))
        assertFalse(canSendText(" \n"))
        assertFalse(canSendText("hi\u202e"))
        assertFalse(canSendText("hi\ud800"))
        assertTrue(canSendText("foo/bar\n\tcode"))
        val msg = """{"id":"${"a".repeat(32)}","role":"user","text":"secret","at":1,"truncated":false}"""
        fun parse(messages: String) = parseHistory(JsonParser.parseString(
            """{"messages":[$messages],"before":null}""").asJsonObject)
        val parsed = parse(msg)
        assertEquals("secret", parsed.messages.single().text)
        assertFalse(parsed.messages.toString().contains("secret"))
        assertThrows(IllegalArgumentException::class.java) { parse("$msg,$msg") }
        assertThrows(IllegalArgumentException::class.java) { parse(msg.replace("user", "system")) }
        assertThrows(IllegalArgumentException::class.java) { parse(msg.replace("false", "0")) }
    }

    @Test fun overlappingPagesAndLargeBurstsRetainCorrectCursor() {
        fun page(ids: String, cursor: String?) = LanHistory(ids.map {
            LanMessage(it.toString(), "assistant", "body", 1, false)
        }, cursor)
        val full = page("cd", "old").merge(page("abc", null), older = true)
        val next = full.merge(page("de", "new"), older = false)
        assertEquals("abcde", next.messages.joinToString("") { it.id })
        assertNull(next.before)
        val burst = next.merge(page("xy", "gap"), older = false)
        assertEquals("gap", burst.before)
    }

    @Test fun droppedReplyUsesOnlyOriginalReceiptAndNeverReplays() = runBlocking {
        for (reason in listOf("io", "offline", "denied", "revoked", "unavailable", "lostWrite", "lostRead")) {
            verifyUnknownReceipt(reason)
        }
    }

    private suspend fun verifyUnknownReceipt(reason: String) {
        val peer = LanCredentials("localhost", 1234, a.deviceId, a.device, "key")
        var allowed = true
        var write = true
        var sends = 0
        var id = ""
        val wire = object : ChatTransport {
            override fun history(peer: LanCredentials, sessionId: String, before: String?) = error("unexpected")
            override fun send(peer: LanCredentials, sessionId: String, operationId: String, text: String): String {
                assertEquals(a.id, sessionId)
                assertEquals("hello", text)
                sends++
                id = operationId
                when (reason) {
                    "io" -> throw IOException()
                    "lostWrite" -> write = false
                    "lostRead" -> allowed = false
                    else -> throw LanFailure(reason)
                }
                return "queued"
            }
            override fun result(peer: LanCredentials, sessionId: String, operationId: String): String {
                assertEquals(id, operationId)
                return "queued"
            }
        }
        val chat = LanChat(wire) { row, sending ->
            if (allowed && (!sending || write) && row == a) peer else null
        }
        chat.drafts[a] = "hello"
        assertEquals(reason, "unknown", chat.submit(a))
        allowed = true
        write = true
        assertEquals("", chat.drafts[a])
        assertEquals(id, chat.pending(a))
        assertNull(chat.pending(b))
        chat.drafts[a] = "second"
        assertTrue(runCatching { chat.submit(a) }.isFailure)
        assertEquals("queued", chat.check(a))
        assertNull(chat.pending(a))
        allowed = false
        assertTrue(runCatching { chat.submit(a) }.isFailure)
        assertEquals(1, sends)
    }
}
