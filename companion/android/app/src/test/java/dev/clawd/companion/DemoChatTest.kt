package dev.clawd.companion

import com.google.gson.Gson
import com.google.gson.JsonObject
import dev.clawd.companion.protocol.Events
import dev.clawd.companion.protocol.LocalPeer
import dev.clawd.companion.protocol.Receipt
import dev.clawd.companion.protocol.SimulationClient
import dev.clawd.companion.protocol.Target
import dev.clawd.companion.protocol.Welcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DemoChatTest {
    private val a = Target("pc-a", "windows", "claude-code", "default", "heartbeat", 1)
    private val b = a.copy(computer = "pc-b")
    private val chat = DemoChat(setOf(a, b))

    @Test fun localPeerMatchesTheSameLostReceiptVectorsAsTheNodePeer() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "protocol/fixtures.json") }.first { it.isFile }
        val gson = Gson()
        val vectors = gson.fromJson(file.readText(), JsonObject::class.java)
        val welcome = gson.fromJson(vectors["welcome"], Welcome::class.java)
        val session = welcome.sessions.single()
        val target = session.target
        val client = SimulationClient(target.computer, welcome.device)
        val peer = LocalPeer(target, welcome.device, session.project)
        fun connect() {
            val hello = client.hello()
            assertEquals(vectors["hello"], gson.toJsonTree(hello))
            val response = peer.hello(hello)
            assertEquals(welcome, response)
            client.accept(hello, response)
        }
        connect()
        val send = client.send(target, "op-1", "hello", 2000, 1000)
        assertEquals(vectors["send"], gson.toJsonTree(send))
        val queued = peer.send(send)
        assertEquals(gson.fromJson(vectors["queued"], Receipt::class.java), queued)
        assertEquals(queued, peer.send(send))
        client.disconnect()
        peer.disconnect()
        peer.finish(send.operationId)
        peer.finish(send.operationId)
        connect()
        val query = client.query(target, send.operationId)
        assertEquals(vectors["query"], gson.toJsonTree(query))
        val receipt = peer.query(query)
        assertEquals(gson.fromJson(vectors["completed"], Receipt::class.java), receipt)
        assertEquals("completed", client.accept(query, receipt))
        val replay = client.replay(target)
        assertEquals(vectors["replay"], gson.toJsonTree(replay))
        val events = peer.replay(replay)
        assertEquals(gson.fromJson(vectors["events"], Events::class.java), events)
        assertEquals(events.events, client.accept(replay, events))
        assertTrue(peer.replay(client.replay(target)).events.isEmpty())
        assertEquals(1, peer.deliveries)
        peer.revoke()
        assertThrows(IllegalArgumentException::class.java) { peer.query(query) }
        assertThrows(IllegalArgumentException::class.java) { peer.hello(client.hello()) }
    }

    @Test fun fullIdentityIsRequiredForEveryDraftAndDelivery() {
        chat.edit(a, "主力机")
        chat.edit(b, "轻薄本")
        for (wrong in listOf(
            a.copy(environment = "wsl"), a.copy(agent = "codex"), a.copy(profile = "other"),
            a.copy(session = "other"), a.copy(generation = 2),
        )) {
            assertFalse(chat.edit(wrong, "not allowed").enabled)
            assertEquals(ChatSnapshot(), chat.send(wrong))
        }
        assertEquals("主力机", chat.snapshot(a).draft)
        assertEquals("轻薄本", chat.snapshot(b).draft)
        val sent = chat.send(a)
        assertEquals("", sent.draft)
        val message = sent.messages.single()
        assertEquals(ChatStatus.Queued, message.status)
        assertNull(message.reply)
        assertEquals(sent, chat.send(a))
        assertEquals("轻薄本", chat.complete(b, message.operationId).draft)
        assertTrue(chat.snapshot(b).messages.isEmpty())
        val done = chat.complete(a, message.operationId)
        assertEquals(ChatStatus.Completed, done.messages.single().status)
        assertEquals("hello from pc-a", done.messages.single().reply)
        assertEquals(done, chat.complete(a, message.operationId))
        assertNull(sent.messages.single().reply)
    }

    @Test fun lostReceiptRequiresOriginalQueryAndPreservesNextDraft() {
        chat.edit(a, "请检查这个项目 🧭")
        val unknown = chat.send(a, loseReceipt = true)
        val lost = unknown.messages.single()
        assertEquals(ChatStatus.Unknown, lost.status)
        assertNull(lost.reply)
        val next = chat.edit(a, "下一条")
        assertFalse(next.canSend)
        assertEquals(next, chat.complete(a, lost.operationId))
        assertEquals(next, chat.send(a))
        assertEquals(next, chat.recover(a, "stale"))
        val recovered = chat.recover(a, lost.operationId)
        assertEquals(ChatStatus.Completed, recovered.messages.single().status)
        assertEquals("hello from pc-a", recovered.messages.single().reply)
        assertEquals("下一条", recovered.draft)
        assertTrue(recovered.canSend)
        val second = chat.send(a)
        assertEquals(2, second.messages.size)
        assertNotEquals(lost.operationId, second.messages.last().operationId)
        assertEquals(second, chat.recover(a, lost.operationId))
        assertEquals(second, chat.complete(a, lost.operationId))
    }

    @Test fun revocationAndExitEraseStateAndIgnoreDelayedActions() {
        chat.edit(a, "test")
        val lostId = chat.send(a, true).messages.single().operationId
        chat.edit(a, "private")
        chat.edit(b, "other")
        assertEquals(ChatSnapshot(), chat.revoke(a))
        assertEquals(ChatSnapshot(), chat.recover(a, lostId))
        assertEquals("other", chat.snapshot(b).draft)
        chat.close()
        chat.close()
        assertEquals(ChatSnapshot(), chat.edit(b, "later"))
        val fresh = DemoChat(setOf(a))
        fresh.edit(a, "fresh")
        val current = fresh.send(a, true)
        assertEquals(current, fresh.recover(a, lostId))
    }

    @Test fun invalidDraftsNeverSendAndUnicodeLimitsAreMeasuredInBytes() {
        for (text in listOf("", " \n\t　", "\uFEFF", "a\u0000b", "\uD800", "文".repeat(1366), "🙂".repeat(1025))) {
            val edited = chat.edit(a, text)
            assertFalse(edited.validDraft)
            assertEquals(edited, chat.send(a))
        }
        for (text in listOf("中文消息 🌟", "文".repeat(1365) + "!", "🙂".repeat(1024))) {
            assertTrue(chat.edit(a, text).canSend)
            val last = chat.send(a).messages.last()
            assertEquals(text, last.text)
            chat.complete(a, last.operationId)
        }
    }

    @Test fun fullConversationStopsWritesWithoutEvictingPriorMessagesOrBlockingOtherTargets() {
        repeat(256) { index ->
            chat.edit(a, "message $index")
            val last = chat.send(a).messages.last()
            chat.complete(a, last.operationId)
        }
        val full = chat.edit(a, "overflow")
        assertTrue(full.full)
        assertFalse(full.canSend)
        assertEquals(full, chat.send(a))
        assertEquals("message 0", full.messages.first().text)
        assertTrue(chat.edit(b, "other").canSend)
    }
}
