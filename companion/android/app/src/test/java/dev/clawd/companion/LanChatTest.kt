package dev.clawd.companion

import com.google.gson.JsonParser
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

internal class TestReceipts : ReceiptStore {
    var saved = emptyMap<Pair<String, String>, String>()
    var fail = false
    var onSaved: () -> Unit = {}
    override fun load() = saved.also { check(!fail) }
    override fun save(entries: Map<Pair<String, String>, String>) {
        check(!fail)
        saved = entries.toMap()
        onSaved()
    }
}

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

    @Test fun offlineAndBackgroundHideDraftUntilSameGrantReturns() {
        val drafts = ChatDrafts()
        val first = a.copy(chatEpoch = "a".repeat(32))
        val second = b.copy(chatEpoch = first.chatEpoch)
        drafts[first] = "one"
        drafts[second] = "two"
        drafts[c] = "legacy"
        drafts.retain(listOf(second), setOf(a.deviceId))
        assertEquals("", drafts[first])
        assertEquals("two", drafts[second])
        drafts.retain(emptyList(), setOf(a.deviceId, b.deviceId))
        assertEquals("", drafts[second])
        drafts.retain(listOf(first.copy(activity = "attention"), second, c))
        assertEquals("one", drafts[first])
        assertEquals("", drafts[c])
        val replacement = first.copy(chatEpoch = "b".repeat(32))
        drafts.retain(listOf(replacement, second))
        assertEquals("", drafts[first])
        assertEquals("", drafts[replacement])
        drafts[replacement] = "new"
        drafts[first] = ""
        assertEquals("new", drafts[replacement])
        drafts.retain(listOf(first.copy(chat = "read")))
        assertEquals("", drafts[replacement])
        assertEquals("", drafts[second])
    }

    private val peer = LanCredentials("localhost", 1234, a.deviceId, a.device, "key")
    private val store = TestReceipts()
    private var sends = 0
    private var checks = 0
    private var allowed = true
    private var onSend: () -> String = { "unknown" }
    private val transport = object : ChatTransport {
        override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?) = error("unexpected")
        override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String {
            assertEquals(operationId, store.saved[peer.pin to sessionId])
            sends++
            return onSend()
        }
        override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String {
            assertEquals(operationId, store.saved[peer.pin to sessionId])
            checks++
            return "queued"
        }
    }

    private fun newChat() = LanChat(transport, ReceiptLedger(store)) { row, write ->
        peer.takeIf { allowed && (!write || row.chat == "write") }
    }

    @Test fun projectReferenceUsesTheCurrentGrantAndDoesNotSend() = runBlocking {
        val current = a.copy(chatEpoch = "a".repeat(32))
        val other = b.copy(chatEpoch = current.chatEpoch)
        val stale = current.copy(chatEpoch = "b".repeat(32))
        val chat = LanChat(transport, ReceiptLedger(store)) { row, write ->
            peer.takeIf { allowed && write && row == current }
        }
        chat.restore(setOf(a.deviceId, b.deviceId))
        chat.drafts[current] = "Keep this"
        chat.drafts[other] = "Same title"
        assertEquals(DraftInsertResult.Unavailable, chat.insertProjectReference(other, "docs/a.md", "Path:"))
        assertEquals(DraftInsertResult.Unavailable, chat.insertProjectReference(stale, "docs/a.md", "Path:"))
        assertEquals(DraftInsertResult.Inserted, chat.insertProjectReference(current, "docs\\a.md", "Path:"))
        assertEquals("Keep this\n\nPath: docs/a.md", chat.drafts[current])
        assertEquals("Same title", chat.drafts[other])
        chat.drafts[current] = "x".repeat(3989)
        assertEquals(DraftInsertResult.TooLong, chat.insertProjectReference(current, "docs/a.md", "Path:"))
        assertEquals(3989, chat.drafts[current].length)
        allowed = false
        assertEquals(DraftInsertResult.Unavailable, chat.insertProjectReference(current, "a", "Path:"))
        assertEquals(0, sends)
        assertEquals(0, checks)
        assertTrue(store.saved.isEmpty())
    }

    @Test fun relaySendNeverSwitchesRoutesAndUnknownOutcomeUsesOnlyTheOriginalId() = runBlocking {
        val write = a.copy(chatEpoch = "a".repeat(32))
        val endpoint = RelayEndpoint("relay.example", 443, "b".repeat(64), "c".repeat(32), "d".repeat(64))
        val routes = RelayRoutes()
        val operations = mutableListOf<String>()
        var relaySends = 0
        val wire = object : ChatTransport by transport {
            override fun sendThroughRelay(peer: LanCredentials, sessionId: String, chatEpoch: String,
                operationId: String, text: String, relay: RelayEndpoint): String {
                assertSame(endpoint, relay)
                assertEquals(write.id, sessionId)
                assertEquals(write.chatEpoch, chatEpoch)
                assertEquals("fixture", text)
                operations.add(operationId)
                relaySends++
                routes.enable(peer, endpoint)
                return "queued"
            }

            override fun resultThroughRelay(peer: LanCredentials, sessionId: String, chatEpoch: String,
                operationId: String, relay: RelayEndpoint): String {
                assertSame(endpoint, relay)
                assertEquals(write.chatEpoch, chatEpoch)
                operations.add(operationId)
                return "queued"
            }
        }
        routes.enable(peer, endpoint)
        val chat = LanChat(wire, ReceiptLedger(store), { routes.current[it.pin] }) { row, _ -> peer.takeIf { row == write } }
        chat.restore(setOf(peer.pin))
        chat.drafts[write] = "fixture"
        assertEquals("unknown", chat.submit(write))
        assertEquals(operations.single(), chat.pending(write))
        assertEquals("queued", chat.check(write))
        assertEquals(operations[0], operations[1])
        assertEquals(1, relaySends)
        assertEquals(0, sends)
        assertEquals(0, checks)
        assertNull(chat.pending(write))
    }

    @Test fun relayWriteSummariesRequireInteractiveCapability() {
        val epoch = "a".repeat(32)
        val payload = JsonParser.parseString("""{"v":1,"ok":true,"allowed":true,"name":"fixture","sessions":[
            {"id":"a","title":"Same","project":"P","agent":"Codex","updatedAtMillis":1,"chat":"write","chatEpoch":"$epoch"}
        ]}""").asJsonObject
        validateRelaySummary(payload, interactive = true)
        assertThrows(IllegalArgumentException::class.java) { validateRelaySummary(payload, history = true) }
        assertThrows(IllegalArgumentException::class.java) { validateRelaySummary(payload) }
    }

    @Test fun aRelayHistoryPageCannotSurviveRouteReplacementOrFallBackToLan() = runBlocking {
        val read = a.copy(chat = "read", chatEpoch = "a".repeat(32))
        val endpoint = RelayEndpoint("relay.example", 443, "b".repeat(64), "c".repeat(32), "d".repeat(64))
        val routes = RelayRoutes()
        val routedReads = java.util.concurrent.atomic.AtomicInteger(0)
        var changed = false
        val wire = object : ChatTransport by transport {
            override fun historyThroughRelay(peer: LanCredentials, sessionId: String, chatEpoch: String, before: String?,
                relay: RelayEndpoint): LanHistory {
                assertEquals(read.chatEpoch, chatEpoch)
                assertSame(endpoint, relay)
                routedReads.incrementAndGet()
                if (changed) routes.enable(peer, endpoint)
                return LanHistory(emptyList(), null)
            }
        }
        routes.enable(peer, endpoint)
        val chat = LanChat(wire, ReceiptLedger(store), { routes.current[it.pin] }) { row, write ->
            peer.takeIf { row == read && !write }
        }
        assertTrue(chat.history(read, null).messages.isEmpty())
        changed = true
        assertEquals("denied", (runCatching { chat.history(read, null) }.exceptionOrNull() as LanFailure).reason)
        assertEquals(2, routedReads.get())
        assertEquals(0, sends)
    }

    @Test fun epochIsOmittedForLegacyAndValidatedForNewHosts() {
        val legacy = com.google.gson.JsonObject().apply { addChatEpoch(null) }
        assertFalse(legacy.has("chatEpoch"))
        val epoch = "a1".repeat(16)
        val current = com.google.gson.JsonObject().apply { addChatEpoch(epoch) }
        assertEquals(epoch, current.get("chatEpoch").asString)
        for (bad in listOf("", epoch.uppercase(), epoch.dropLast(1), epoch + "0")) {
            assertThrows(IllegalArgumentException::class.java) { legacy.addChatEpoch(bad) }
        }
        assertFalse(legacy.has("chatEpoch"))
    }

    @Test fun transportAlwaysUsesCurrentRowGrantIncludingRestoredLookups() = runBlocking {
        val seen = mutableListOf<String?>()
        val wire = object : ChatTransport {
            override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?): LanHistory {
                seen.add(chatEpoch)
                return LanHistory(emptyList(), null)
            }
            override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String {
                seen.add(chatEpoch)
                return "unknown"
            }
            override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String {
                seen.add(chatEpoch)
                return "queued"
            }
        }
        val first = a.copy(chatEpoch = "a".repeat(32))
        val next = a.copy(chatEpoch = "b".repeat(32))
        val chat = LanChat(wire, ReceiptLedger(store)) { _, _ -> peer }
        chat.restore(setOf(a.deviceId))
        chat.history(first, null)
        chat.drafts[first] = "hello"
        assertEquals("unknown", chat.submit(first))
        val restarted = LanChat(wire, ReceiptLedger(store)) { _, _ -> peer }
        restarted.restore(setOf(a.deviceId))
        assertEquals("queued", restarted.check(next))
        restarted.history(a, null)
        assertEquals(listOf(first.chatEpoch, first.chatEpoch, next.chatEpoch, null), seen)
    }

    @Test fun restartRequiresExplicitAuthorizedLookupAndDurableCleanup() = runBlocking {
        val chat = newChat()
        chat.restore(setOf(a.deviceId))
        chat.drafts[a] = "private"
        assertEquals("unknown", chat.submit(a))
        val op = requireNotNull(chat.pending(a))
        val restored = newChat()
        restored.restore(setOf(a.deviceId))
        assertEquals("", restored.drafts[a])
        assertEquals(op, restored.pending(a))
        assertNull(restored.pending(b))
        assertEquals(0, checks)
        restored.drafts[a] = "duplicate"
        assertTrue(runCatching { restored.submit(a) }.isFailure)
        assertTrue(runCatching { restored.check(a.copy(chat = "read")) }.isFailure)
        allowed = false
        assertTrue(runCatching { restored.check(a) }.isFailure)
        allowed = true
        assertEquals(0, checks)
        store.fail = true
        assertTrue(runCatching { restored.check(a) }.isFailure)
        assertEquals(op, restored.pending(a))
        store.fail = false
        assertEquals("queued", restored.check(a))
        assertTrue(store.saved.isEmpty())
        assertEquals(1, sends)
    }

    @Test fun controllersShareOutstandingWritesAndNeverReloadStaleSnapshots() = runBlocking {
        val ledger = ReceiptLedger(store)
        val peers = listOf(a, b).associate { it.deviceId to LanCredentials("localhost", 1234, it.deviceId, it.device, "key") }
        fun controller() = LanChat(transport, ledger) { row, _ -> peers[row.deviceId] }
        val first = controller()
        val second = controller()
        first.restore(peers.keys)
        first.drafts[a] = "one"
        second.drafts[b] = "two"
        val firstWrite = async { first.submit(a) }
        val secondWrite = async {
            second.restore(setOf(b.deviceId))
            second.submit(b)
        }
        assertEquals("unknown", firstWrite.await())
        assertEquals("unknown", secondWrite.await())
        assertEquals(2, store.saved.size)
        assertEquals(first.pending(a), second.pending(a))
        assertEquals(second.pending(b), first.pending(b))
        second.restore(emptySet())
        first.drafts[b] = "duplicate"
        assertTrue(runCatching { first.submit(b) }.isFailure)
        first.acknowledge(a, requireNotNull(second.pending(a)))
        assertNull(second.pending(a))
        assertEquals(mapOf((b.deviceId to b.id) to requireNotNull(first.pending(b))), store.saved)
        val restarted = newChat()
        restarted.restore(peers.keys)
        assertEquals(second.pending(b), restarted.pending(b))
    }

    @Test fun restoreFailureCanBeRetriedByAnotherControllerWithoutLosingRecords() = runBlocking {
        val ledger = ReceiptLedger(store)
        val first = LanChat(transport, ledger) { _, _ -> peer }
        val second = LanChat(transport, ledger) { _, _ -> peer }
        val op = "f".repeat(32)
        store.saved = mapOf((a.deviceId to a.id) to op)
        store.fail = true
        assertTrue(runCatching { first.restore(setOf(a.deviceId)) }.isFailure)
        store.fail = false
        second.restore(setOf(a.deviceId))
        assertEquals(op, first.pending(a))
        first.drafts[a] = "duplicate"
        assertTrue(runCatching { first.submit(a) }.isFailure)
        assertEquals(0, sends)
    }

    @Test fun failedPersistenceBlocksDispatchAndPreservesDraft() = runBlocking {
        val chat = newChat()
        store.fail = true
        assertTrue(runCatching { chat.restore(setOf(a.deviceId)) }.isFailure)
        chat.drafts[a] = "draft"
        assertTrue(runCatching { chat.submit(a) }.isFailure)
        store.fail = false
        chat.restore(setOf(a.deviceId))
        store.fail = true
        assertTrue(runCatching { chat.submit(a) }.isFailure)
        assertEquals("draft", chat.drafts[a])
        assertNull(chat.pending(a))
        assertEquals(0, sends)
    }

    @Test fun revokedPairAndOrphanedReceiptsAreRemovedIndependently() = runBlocking {
        store.saved = listOf(a, b, c).associate { (it.deviceId to it.id) to "a".repeat(32) }
        val chat = newChat()
        chat.restore(setOf(a.deviceId))
        assertNull(chat.pending(b))
        chat.forget(a.deviceId)
        assertTrue(store.saved.isEmpty())
        val repaired = newChat()
        repaired.restore(setOf(a.deviceId))
        assertNull(repaired.pending(a))
    }

    @Test fun revokeDuringPreflightPreventsDispatch() = runBlocking {
        val chat = newChat()
        chat.restore(setOf(a.deviceId))
        chat.drafts[a] = "pending"
        store.onSaved = { allowed = false }
        assertTrue(runCatching { chat.submit(a) }.isFailure)
        assertEquals(0, sends)
        assertTrue(store.saved.isEmpty())
        assertNull(chat.pending(a))
    }

    @Test fun lateFailureDoesNotRestoreTextIntoNewGrant() = runBlocking {
        val chat = newChat()
        val old = a.copy(chatEpoch = "1".repeat(32))
        val next = old.copy(chatEpoch = "2".repeat(32))
        chat.restore(setOf(a.deviceId))
        chat.drafts[old] = "old"
        onSend = { allowed = false; "failed" }
        assertEquals("unknown", chat.submit(old))
        allowed = true
        assertEquals("", chat.drafts[next])
        assertEquals("", chat.drafts[old])
        val op = requireNotNull(chat.pending(next))
        assertTrue(runCatching { chat.acknowledge(next, "wrong") }.isFailure)
        chat.acknowledge(next, op)
        assertTrue(store.saved.isEmpty())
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

    @Test fun toolActivityWireTypesAndReadingUpdates() {
        val item = """{"id":"${"a".repeat(32)}","kind":"read","at":1}"""
        val msg = """{"id":"${"b".repeat(32)}","role":"assistant","text":"body","at":1,"truncated":false}"""
        fun parse(items: String, requested: Boolean = true) = parseHistory(JsonParser.parseString(
            """{"messages":[$msg],"before":null,"activity":[$items]}""").asJsonObject, requested)
        assertTrue(parse(item, requested = false).activity.isEmpty())
        val page = parse(item)
        assertEquals(ChatToolKind.Read, page.activity.single().kind)
        assertThrows(IllegalArgumentException::class.java) { parse("$item,$item") }
        assertThrows(IllegalArgumentException::class.java) { parse(item.replace("read", "raw_tool_name")) }
        assertThrows(IllegalArgumentException::class.java) {
            parse(item.replace("}", ""","payload":"private"}"""))
        }
        val reading = ChatReading().receive(parse(""), older = false, follow = true)
            .receive(page, older = false, follow = false)
        assertTrue(reading.history!!.activity.isEmpty())
        assertEquals(page.activity, reading.latest().history!!.activity)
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
            override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?) = error("unexpected")
            override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String {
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
            override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String {
                assertEquals(id, operationId)
                return "queued"
            }
        }
        val chat = LanChat(wire, ReceiptLedger(TestReceipts())) { row, sending ->
            if (allowed && (!sending || write) && row == a) peer else null
        }
        chat.restore(setOf(a.deviceId))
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
